/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LocalSubnetValidator
import com.babycam.core.model.security.LogSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class OnvifMediaPtzClient(
    baseHttpClient: OkHttpClient,
    private val pullParserProvider: PullParserProvider,
    private val clockProvider: ClockProvider,
    private val lanPolicy: LanPolicy = LanPolicy()
) {
    private val soapHttpClient: OkHttpClient = baseHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(3_000L, TimeUnit.MILLISECONDS)
        .readTimeout(5_000L, TimeUnit.MILLISECONDS)
        .build()

    private val ptzHttpClient: OkHttpClient = baseHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(1_500L, TimeUnit.MILLISECONDS)
        .readTimeout(2_000L, TimeUnit.MILLISECONDS)
        .build()

    private enum class AuthMode {
        WS_SECURITY,
        HTTP_DIGEST
    }

    private data class CachedEndpoints(
        val media2Url: String? = null,
        val media1Url: String? = null,
        val ptzUrl: String? = null,
        val eventsUrl: String? = null
    )

    private val clockOffsetsByKey = ConcurrentHashMap<String, Long>()
    private val lastResyncAtMsByKey = ConcurrentHashMap<String, Long>()
    private val authModeByKey = ConcurrentHashMap<String, AuthMode>()
    private val endpointsByKey = ConcurrentHashMap<String, CachedEndpoints>()
    private val activeMoveCalls = ConcurrentHashMap<String, Call>()
    private val timeoutUnsupportedCameras = ConcurrentHashMap.newKeySet<String>()

    fun isPtzTimeoutSupported(cameraId: String): Boolean = cameraId !in timeoutUnsupportedCameras

    internal fun getClockOffsetMs(host: String, port: Int, fallbackOffsetMs: Long = 0L): Long =
        clockOffsetsByKey[hostPortKey(host, port)] ?: fallbackOffsetMs

    internal fun getCachedEventServiceUrl(host: String, port: Int): String =
        endpointsByKey[hostPortKey(host, port)]?.eventsUrl
            ?: "http://$host:$port/onvif/event_service"

    suspend fun getSystemDateAndTime(host: String, port: Int): Result<Long> = runCatchingExceptCancel {
        validateHostAndPort(host, port)
        val deviceUrl = "http://$host:$port/onvif/device_service"
        val body = wrapSoapEnvelope(
            securityHeader = null,
            bodyXml = """<tds:GetSystemDateAndTime xmlns:tds="http://www.onvif.org/ver10/device/wsdl"/>"""
        )

        val response = executeSoap(
            client = soapHttpClient,
            url = deviceUrl,
            soapAction = "http://www.onvif.org/ver10/device/wsdl/GetSystemDateAndTime",
            envelopeXml = body
        )

        if (response.httpStatus !in 200..299) {
            val fault = runCatching { SoapParser.parseSoapFault(pullParserProvider, response.bodyXml) }.getOrNull()
            if (fault != null) {
                throw OnvifSoapFaultException(response.httpStatus, fault.code, fault.subcode, fault.reason)
            }
            throw IOException("GetSystemDateAndTime failed with HTTP ${response.httpStatus}")
        }

        val cameraInstant = SoapParser.parseSystemDateAndTime(pullParserProvider, response.bodyXml)
            ?: throw IOException("Camera returned GetSystemDateAndTime without valid UTCDateTime or LocalDateTime")

        val offsetMs = cameraInstant.toEpochMilli() - clockProvider.now().toEpochMilli()
        val key = hostPortKey(host, port)
        clockOffsetsByKey[key] = offsetMs
        lastResyncAtMsByKey[key] = clockProvider.now().toEpochMilli()
        offsetMs
    }

    internal suspend fun resyncClockIfAllowed(host: String, port: Int): Long? {
        val key = hostPortKey(host, port)
        val nowMs = clockProvider.now().toEpochMilli()
        val lastMs = lastResyncAtMsByKey[key]
        if (lastMs != null && (nowMs - lastMs) < CLOCK_RESYNC_RATE_LIMIT_MS) {
            return null
        }
        lastResyncAtMsByKey[key] = nowMs
        return getSystemDateAndTime(host, port).getOrNull()
    }

    suspend fun probeCamera(
        host: String,
        port: Int,
        username: String,
        password: String
    ): Result<OnvifProbeResult> = runCatchingExceptCancel {
        validateHostAndPort(host, port)
        val key = hostPortKey(host, port)
        lastResyncAtMsByKey[key] = clockProvider.now().toEpochMilli()

        val clockOffsetMs = getSystemDateAndTime(host, port).fold(
            onSuccess = { it },
            onFailure = { err ->
                if (err is OnvifSoapFaultException || err is IllegalArgumentException) {
                    0L
                } else if (err is OnvifXmlSecurityException) {
                    throw err
                } else {
                    throw err
                }
            }
        )

        val deviceUrl = "http://$host:$port/onvif/device_service"
        val services = discoverServices(host, port, deviceUrl, username, password, clockOffsetMs)
        val normalizedEndpoints = CachedEndpoints(
            media2Url = services.media2Url?.let { normalizeEndpoint(it, host, port) },
            media1Url = services.media1Url?.let { normalizeEndpoint(it, host, port) },
            ptzUrl = services.ptzUrl?.let { normalizeEndpoint(it, host, port) },
            eventsUrl = services.eventsUrl?.let { normalizeEndpoint(it, host, port) }
        )
        endpointsByKey[key] = normalizedEndpoints

        val (profiles, usingMedia2, activeMediaUrl) = fetchProfiles(
            host = host,
            port = port,
            endpoints = normalizedEndpoints,
            username = username,
            password = password,
            initialOffsetMs = getClockOffsetMs(host, port, clockOffsetMs)
        )

        // Filter out non-RTSP-playable video encodings (e.g., Tapo C200 profile_3 JPEG/MJPEG stream8)
        // which Media3 RtspMediaSource cannot play, and prefer H.264 profiles when available.
        val playableProfiles = profiles
            .filter { !isUnsupportedRtspVideoEncoding(it.videoEncoding) }
            .ifEmpty { profiles }
        val h264Profiles = playableProfiles
            .filter { isH264Encoding(it.videoEncoding) }
            .ifEmpty { playableProfiles }

        val rankedByAreaDesc = h264Profiles.sortedWith(
            compareByDescending<SoapParser.ParsedProfile> { it.width.toLong() * it.height.toLong() }
                .thenByDescending { it.bitrateLimit }
        )
        val mainProfile = rankedByAreaDesc.firstOrNull()

        val viableSubCandidates = h264Profiles.filter { it.width >= 320 && it.height >= 240 }
        val subPool = viableSubCandidates.ifEmpty { h264Profiles }
        val subProfile = subPool.minWithOrNull(
            compareBy<SoapParser.ParsedProfile> { it.width.toLong() * it.height.toLong() }
                .thenBy { it.bitrateLimit }
        )

        val currentOffset = getClockOffsetMs(host, port, clockOffsetMs)
        val mainStreamUri = mainProfile?.let {
            fetchStreamUri(host, port, activeMediaUrl, usingMedia2, it.token, username, password, currentOffset)
        }
        val subStreamUri = when {
            subProfile == null -> null
            subProfile.token == mainProfile?.token -> mainStreamUri
            else -> fetchStreamUri(host, port, activeMediaUrl, usingMedia2, subProfile.token, username, password, currentOffset)
        }

        val ptzProfile = mainProfile?.takeIf { it.hasPtzConfig }
            ?: profiles.firstOrNull { it.hasPtzConfig }
        val ptzUrl = normalizedEndpoints.ptzUrl
        val ptzSupported = ptzUrl != null && ptzProfile != null

        val ptzOptions = if (ptzSupported) {
            val configToken = ptzProfile.ptzConfigToken ?: ptzProfile.token
            fetchPtzOptions(host, port, ptzUrl, configToken, username, password, currentOffset)
                ?: SoapParser.ParsedPtzOptions(
                    ptzTimeoutSupported = ptzProfile.hasDefaultPtzTimeout || true
                )
        } else {
            SoapParser.ParsedPtzOptions(ptzTimeoutSupported = false)
        }

        val onvifMotionSupported = normalizedEndpoints.eventsUrl != null &&
            (services.wsPullPointSupport != false)

        OnvifProbeResult(
            clockOffsetMs = getClockOffsetMs(host, port, clockOffsetMs),
            mainStreamUri = mainStreamUri,
            subStreamUri = subStreamUri,
            mainProfileToken = mainProfile?.token,
            subProfileToken = subProfile?.token,
            ptzSupported = ptzSupported,
            ptzProfileToken = if (ptzSupported) ptzProfile.token else null,
            ptzTimeoutSupported = if (ptzSupported) ptzOptions.ptzTimeoutSupported else false,
            ptzPanMin = ptzOptions.panMin,
            ptzPanMax = ptzOptions.panMax,
            ptzTiltMin = ptzOptions.tiltMin,
            ptzTiltMax = ptzOptions.tiltMax,
            onvifMotionSupported = onvifMotionSupported
        )
    }

    suspend fun continuousMove(
        camera: CameraConfig,
        password: String,
        pan: Float,
        tilt: Float
    ): Result<Unit> = runCatchingExceptCancel {
        validateHostAndPort(camera.host, camera.onvifPort)
        if (!camera.ptzSupported || camera.ptzProfileToken.isNullOrBlank()) {
            throw IllegalStateException("Camera ${camera.id} does not support PTZ")
        }

        val ptzUrl = endpointsByKey[hostPortKey(camera.host, camera.onvifPort)]?.ptzUrl
            ?: "http://${camera.host}:${camera.onvifPort}/onvif/ptz_service"
        val profileToken = camera.ptzProfileToken!!
        val clampedPan = pan.coerceIn(
            minOf(camera.ptzPanMin, camera.ptzPanMax),
            maxOf(camera.ptzPanMin, camera.ptzPanMax)
        )
        val clampedTilt = tilt.coerceIn(
            minOf(camera.ptzTiltMin, camera.ptzTiltMax),
            maxOf(camera.ptzTiltMin, camera.ptzTiltMax)
        )

        val includeTimeout = camera.ptzTimeoutSupported && camera.id !in timeoutUnsupportedCameras
        val action = "http://www.onvif.org/ver20/ptz/wsdl/ContinuousMove"
        val firstBody = buildContinuousMoveBody(profileToken, clampedPan, clampedTilt, includeTimeout)

        try {
            executeAuthenticatedSoap(
                client = ptzHttpClient,
                host = camera.host,
                port = camera.onvifPort,
                url = ptzUrl,
                soapAction = action,
                bodyXml = firstBody,
                username = camera.username,
                password = password,
                initialOffsetMs = getClockOffsetMs(camera.host, camera.onvifPort, camera.clockOffsetMs),
                trackMoveCallForCameraId = camera.id
            )
        } catch (fault: OnvifSoapFaultException) {
            if (includeTimeout && !isAuthFault(fault)) {
                // Tapo C200 commonly rejects <tptz:Timeout>; disable timeout for this camera & retry once.
                timeoutUnsupportedCameras.add(camera.id)
                val retryBody = buildContinuousMoveBody(profileToken, clampedPan, clampedTilt, includeTimeout = false)
                executeAuthenticatedSoap(
                    client = ptzHttpClient,
                    host = camera.host,
                    port = camera.onvifPort,
                    url = ptzUrl,
                    soapAction = action,
                    bodyXml = retryBody,
                    username = camera.username,
                    password = password,
                    initialOffsetMs = getClockOffsetMs(camera.host, camera.onvifPort, camera.clockOffsetMs),
                    trackMoveCallForCameraId = camera.id
                )
            } else {
                throw fault
            }
        }
        Unit
    }

    suspend fun stopPtz(camera: CameraConfig, password: String): Result<Unit> = withContext(NonCancellable) {
        runCatchingExceptCancel {
            validateHostAndPort(camera.host, camera.onvifPort)
            val profileToken = camera.ptzProfileToken
                ?: throw IllegalStateException("Camera ${camera.id} missing ptzProfileToken")

            activeMoveCalls.remove(camera.id)?.cancel()

            val ptzUrl = endpointsByKey[hostPortKey(camera.host, camera.onvifPort)]?.ptzUrl
                ?: "http://${camera.host}:${camera.onvifPort}/onvif/ptz_service"
            val action = "http://www.onvif.org/ver20/ptz/wsdl/Stop"
            val stopBody = """
                <tptz:Stop xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl">
                  <tptz:ProfileToken>${XmlHardening.escapeXml(profileToken)}</tptz:ProfileToken>
                  <tptz:PanTilt>true</tptz:PanTilt>
                  <tptz:Zoom>false</tptz:Zoom>
                </tptz:Stop>
            """.trimIndent()

            val retryDelaysMs = longArrayOf(0L, 150L, 400L)
            var lastError: Throwable? = null
            var forceCloseNext = false

            for (attemptIndex in retryDelaysMs.indices) {
                val waitMs = retryDelaysMs[attemptIndex]
                if (waitMs > 0L) delay(waitMs)
                try {
                    executeAuthenticatedSoap(
                        client = ptzHttpClient,
                        host = camera.host,
                        port = camera.onvifPort,
                        url = ptzUrl,
                        soapAction = action,
                        bodyXml = stopBody,
                        username = camera.username,
                        password = password,
                        initialOffsetMs = getClockOffsetMs(camera.host, camera.onvifPort, camera.clockOffsetMs),
                        forceConnectionClose = forceCloseNext
                    )
                    return@runCatchingExceptCancel Unit
                } catch (e: IOException) {
                    lastError = e
                    forceCloseNext = true
                } catch (e: OnvifSoapFaultException) {
                    lastError = e
                    if (isAuthFault(e)) throw e
                }
            }
            throw (lastError ?: IOException("PTZ Stop failed after 3 attempts"))
        }
    }

    private fun buildContinuousMoveBody(
        profileToken: String,
        pan: Float,
        tilt: Float,
        includeTimeout: Boolean
    ): String {
        val panStr = String.format(Locale.US, "%.4f", pan)
        val tiltStr = String.format(Locale.US, "%.4f", tilt)
        val timeoutXml = if (includeTimeout) "\n  <tptz:Timeout>PT2S</tptz:Timeout>" else ""
        return """
            <tptz:ContinuousMove xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"
                                 xmlns:tt="http://www.onvif.org/ver10/schema">
              <tptz:ProfileToken>${XmlHardening.escapeXml(profileToken)}</tptz:ProfileToken>
              <tptz:Velocity>
                <tt:PanTilt x="$panStr" y="$tiltStr"/>
              </tptz:Velocity>$timeoutXml
            </tptz:ContinuousMove>
        """.trimIndent()
    }

    private suspend fun discoverServices(
        host: String,
        port: Int,
        deviceUrl: String,
        username: String,
        password: String,
        offsetMs: Long
    ): SoapParser.ParsedServices {
        val getServicesBody = """
            <tds:GetServices xmlns:tds="http://www.onvif.org/ver10/device/wsdl">
              <tds:IncludeCapability>true</tds:IncludeCapability>
            </tds:GetServices>
        """.trimIndent()

        val servicesAttempt = runCatchingExceptCancel {
            val xml = executeAuthenticatedSoap(
                client = soapHttpClient,
                host = host,
                port = port,
                url = deviceUrl,
                soapAction = "http://www.onvif.org/ver10/device/wsdl/GetServices",
                bodyXml = getServicesBody,
                username = username,
                password = password,
                initialOffsetMs = offsetMs
            )
            SoapParser.parseGetServices(pullParserProvider, xml)
        }

        servicesAttempt.getOrNull()?.let { parsed ->
            if (parsed.media2Url != null || parsed.media1Url != null || parsed.ptzUrl != null || parsed.eventsUrl != null) {
                return parsed
            }
        }

        val err = servicesAttempt.exceptionOrNull()
        if (err is OnvifAuthException || err is SecurityException) throw err

        val getCapabilitiesBody = """
            <tds:GetCapabilities xmlns:tds="http://www.onvif.org/ver10/device/wsdl">
              <tds:Category>All</tds:Category>
            </tds:GetCapabilities>
        """.trimIndent()
        val capXml = executeAuthenticatedSoap(
            client = soapHttpClient,
            host = host,
            port = port,
            url = deviceUrl,
            soapAction = "http://www.onvif.org/ver10/device/wsdl/GetCapabilities",
            bodyXml = getCapabilitiesBody,
            username = username,
            password = password,
            initialOffsetMs = getClockOffsetMs(host, port, offsetMs)
        )
        return SoapParser.parseGetCapabilities(pullParserProvider, capXml)
    }

    private suspend fun fetchProfiles(
        host: String,
        port: Int,
        endpoints: CachedEndpoints,
        username: String,
        password: String,
        initialOffsetMs: Long
    ): Triple<List<SoapParser.ParsedProfile>, Boolean, String> {
        val media2Url = endpoints.media2Url
        val media1Url = endpoints.media1Url ?: "http://$host:$port/onvif/media_service"

        if (media2Url != null) {
            val tr2Attempt = runCatchingExceptCancel {
                val xml = executeAuthenticatedSoap(
                    client = soapHttpClient,
                    host = host,
                    port = port,
                    url = media2Url,
                    soapAction = "http://www.onvif.org/ver20/media/wsdl/GetProfiles",
                    bodyXml = """
                        <tr2:GetProfiles xmlns:tr2="http://www.onvif.org/ver20/media/wsdl">
                          <tr2:Type>All</tr2:Type>
                        </tr2:GetProfiles>
                    """.trimIndent(),
                    username = username,
                    password = password,
                    initialOffsetMs = initialOffsetMs
                )
                SoapParser.parseProfiles(pullParserProvider, xml)
            }
            val err = tr2Attempt.exceptionOrNull()
            if (err is OnvifAuthException || err is SecurityException) throw err
            val profiles = tr2Attempt.getOrNull()
            if (!profiles.isNullOrEmpty()) {
                return Triple(profiles, true, media2Url)
            }
        }

        val trtXml = executeAuthenticatedSoap(
            client = soapHttpClient,
            host = host,
            port = port,
            url = media1Url,
            soapAction = "http://www.onvif.org/ver10/media/wsdl/GetProfiles",
            bodyXml = """<trt:GetProfiles xmlns:trt="http://www.onvif.org/ver10/media/wsdl"/>""",
            username = username,
            password = password,
            initialOffsetMs = getClockOffsetMs(host, port, initialOffsetMs)
        )
        val trtProfiles = SoapParser.parseProfiles(pullParserProvider, trtXml)
        return Triple(trtProfiles, false, media1Url)
    }

    private suspend fun fetchStreamUri(
        host: String,
        port: Int,
        mediaUrl: String,
        useMedia2: Boolean,
        profileToken: String,
        username: String,
        password: String,
        offsetMs: Long
    ): String? {
        val escapedToken = XmlHardening.escapeXml(profileToken)
        val (soapAction, bodyXml) = if (useMedia2) {
            "http://www.onvif.org/ver20/media/wsdl/GetStreamUri" to """
                <tr2:GetStreamUri xmlns:tr2="http://www.onvif.org/ver20/media/wsdl">
                  <tr2:Protocol>RTSP</tr2:Protocol>
                  <tr2:ProfileToken>$escapedToken</tr2:ProfileToken>
                </tr2:GetStreamUri>
            """.trimIndent()
        } else {
            "http://www.onvif.org/ver10/media/wsdl/GetStreamUri" to """
                <trt:GetStreamUri xmlns:trt="http://www.onvif.org/ver10/media/wsdl"
                                  xmlns:tt="http://www.onvif.org/ver10/schema">
                  <trt:StreamSetup>
                    <tt:Stream>RTP-Unicast</tt:Stream>
                    <tt:Transport>
                      <tt:Protocol>RTSP</tt:Protocol>
                    </tt:Transport>
                  </trt:StreamSetup>
                  <trt:ProfileToken>$escapedToken</trt:ProfileToken>
                </trt:GetStreamUri>
            """.trimIndent()
        }

        val xml = executeAuthenticatedSoap(
            client = soapHttpClient,
            host = host,
            port = port,
            url = mediaUrl,
            soapAction = soapAction,
            bodyXml = bodyXml,
            username = username,
            password = password,
            initialOffsetMs = offsetMs
        )
        val rawUri = SoapParser.parseStreamUri(pullParserProvider, xml) ?: return null
        return LocalSubnetValidator.validateLanRtspUri(rawUri, lanPolicy).getOrThrow()
    }

    private suspend fun fetchPtzOptions(
        host: String,
        port: Int,
        ptzUrl: String,
        configurationToken: String,
        username: String,
        password: String,
        offsetMs: Long
    ): SoapParser.ParsedPtzOptions? {
        val attempt = runCatchingExceptCancel {
            val xml = executeAuthenticatedSoap(
                client = soapHttpClient,
                host = host,
                port = port,
                url = ptzUrl,
                soapAction = "http://www.onvif.org/ver20/ptz/wsdl/GetConfigurationOptions",
                bodyXml = """
                    <tptz:GetConfigurationOptions xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl">
                      <tptz:ConfigurationToken>${XmlHardening.escapeXml(configurationToken)}</tptz:ConfigurationToken>
                    </tptz:GetConfigurationOptions>
                """.trimIndent(),
                username = username,
                password = password,
                initialOffsetMs = offsetMs
            )
            SoapParser.parsePtzConfigurationOptions(pullParserProvider, xml)
        }
        val err = attempt.exceptionOrNull()
        if (err is OnvifAuthException || err is SecurityException) throw err
        return attempt.getOrNull()
    }

    internal suspend fun executeAuthenticatedSoap(
        client: OkHttpClient,
        host: String,
        port: Int,
        url: String,
        soapAction: String?,
        bodyXml: String,
        username: String,
        password: String,
        initialOffsetMs: Long,
        headerExtraXml: String = "",
        forceConnectionClose: Boolean = false,
        trackMoveCallForCameraId: String? = null
    ): String {
        LocalSubnetValidator.validateLanHttpUrl(url, lanPolicy).getOrThrow()
        val key = hostPortKey(host, port)
        val authedClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .authenticator(OnvifDigestAuthenticator { username to password })
            .build()

        var offset = getClockOffsetMs(host, port, initialOffsetMs)
        var resyncAttempted = false

        while (true) {
            val includeWsse = authModeByKey[key] != AuthMode.HTTP_DIGEST
            val securityHeader = if (includeWsse) {
                WsSecurity.buildSecurityHeader(
                    username = username,
                    password = password,
                    now = clockProvider.now(),
                    clockOffsetMs = offset
                )
            } else {
                null
            }

            val envelope = wrapSoapEnvelope(
                securityHeader = securityHeader,
                headerExtraXml = headerExtraXml,
                bodyXml = bodyXml
            )

            val result = executeSoap(
                client = authedClient,
                url = url,
                soapAction = soapAction,
                envelopeXml = envelope,
                forceConnectionClose = forceConnectionClose,
                trackMoveCallForCameraId = trackMoveCallForCameraId
            )

            if (result.httpStatus in 300..399) {
                throw SecurityException("Blocked HTTP redirect (${result.httpStatus}) from $url")
            }

            if (result.usedDigestAuth && result.httpStatus in 200..299) {
                authModeByKey[key] = AuthMode.HTTP_DIGEST
            }

            val fault = if (result.bodyXml.isNotEmpty() &&
                (result.httpStatus !in 200..299 || result.bodyXml.contains("Fault"))
            ) {
                runCatching { SoapParser.parseSoapFault(pullParserProvider, result.bodyXml) }.getOrNull()
            } else {
                null
            }

            val isAuthChallengeOrFault = result.httpStatus == 401 || (fault != null && isAuthFault(fault))
            if (isAuthChallengeOrFault) {
                if (!resyncAttempted) {
                    resyncAttempted = true
                    val updatedOffset = resyncClockIfAllowed(host, port)
                    if (updatedOffset != null) {
                        offset = updatedOffset
                        authModeByKey[key] = AuthMode.WS_SECURITY
                        continue
                    }
                }
                val detail = fault?.let { "${it.subcode ?: it.code}: ${it.reason}" } ?: "HTTP ${result.httpStatus}"
                throw OnvifAuthException(LogSanitizer.redact("ONVIF authentication failed ($detail)"))
            }

            if (fault != null) {
                throw OnvifSoapFaultException(result.httpStatus, fault.code, fault.subcode, fault.reason)
            }

            if (result.httpStatus !in 200..299) {
                throw IOException("ONVIF SOAP HTTP error ${result.httpStatus} from $url")
            }

            return result.bodyXml
        }
    }

    internal data class SoapHttpResponse(
        val httpStatus: Int,
        val bodyXml: String,
        val usedDigestAuth: Boolean
    )

    internal suspend fun executeSoap(
        client: OkHttpClient,
        url: String,
        soapAction: String?,
        envelopeXml: String,
        forceConnectionClose: Boolean = false,
        trackMoveCallForCameraId: String? = null
    ): SoapHttpResponse {
        val contentType = if (!soapAction.isNullOrBlank()) {
            """application/soap+xml; charset=utf-8; action="$soapAction""""
        } else {
            "application/soap+xml; charset=utf-8"
        }

        val requestBuilder = Request.Builder()
            .url(url)
            .post(envelopeXml.toRequestBody(contentType.toMediaType()))
        if (forceConnectionClose) {
            requestBuilder.header("Connection", "close")
        }

        val call = client.newCall(requestBuilder.build())
        if (trackMoveCallForCameraId != null) {
            activeMoveCalls[trackMoveCallForCameraId] = call
        }

        return try {
            withContext(Dispatchers.IO) {
                suspendCancellableCoroutine { cont ->
                    cont.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (cont.isActive) {
                                cont.resumeWithException(IOException(LogSanitizer.redact(e.message ?: "IO error"), e))
                            }
                        }

                        override fun onResponse(call: Call, response: Response) {
                            response.use { resp ->
                                try {
                                    val bodyBytes = readBoundedBytes(resp)
                                    val validatedXml = if (bodyBytes.isNotEmpty()) {
                                        XmlHardening.validateXmlBytes(bodyBytes)
                                    } else {
                                        ""
                                    }
                                    val usedDigest = resp.request.header("Authorization")
                                        ?.startsWith("Digest", ignoreCase = true) == true
                                    if (cont.isActive) {
                                        cont.resume(
                                            SoapHttpResponse(
                                                httpStatus = resp.code,
                                                bodyXml = validatedXml,
                                                usedDigestAuth = usedDigest
                                            )
                                        )
                                    }
                                } catch (t: Throwable) {
                                    if (cont.isActive) {
                                        cont.resumeWithException(t)
                                    }
                                }
                            }
                        }
                    })
                }
            }
        } finally {
            if (trackMoveCallForCameraId != null) {
                activeMoveCalls.remove(trackMoveCallForCameraId, call)
            }
        }
    }

    private fun readBoundedBytes(response: Response): ByteArray {
        val body = response.body ?: return ByteArray(0)
        val contentLength = body.contentLength()
        if (contentLength > XmlHardening.MAX_SOAP_RESPONSE_BYTES) {
            throw OnvifXmlSecurityException(
                "ONVIF XML response Content-Length exceeds ${XmlHardening.MAX_SOAP_RESPONSE_BYTES} bytes"
            )
        }
        val source = body.source()
        val buffer = Buffer()
        val maxPlusOne = XmlHardening.MAX_SOAP_RESPONSE_BYTES.toLong() + 1L
        var total = 0L
        while (total < maxPlusOne) {
            val read = source.read(buffer, maxPlusOne - total)
            if (read == -1L) break
            total += read
        }
        if (total > XmlHardening.MAX_SOAP_RESPONSE_BYTES) {
            throw OnvifXmlSecurityException(
                "ONVIF XML response body exceeds ${XmlHardening.MAX_SOAP_RESPONSE_BYTES} bytes"
            )
        }
        return buffer.readByteArray()
    }

    internal fun wrapSoapEnvelope(
        securityHeader: String?,
        headerExtraXml: String = "",
        bodyXml: String
    ): String {
        val hasHeader = !securityHeader.isNullOrBlank() || headerExtraXml.isNotBlank()
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"""")
            appendLine("""            xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing">""")
            if (hasHeader) {
                appendLine("  <s:Header>")
                if (!securityHeader.isNullOrBlank()) appendLine(securityHeader.prependIndent("    "))
                if (headerExtraXml.isNotBlank()) appendLine(headerExtraXml.prependIndent("    "))
                appendLine("  </s:Header>")
            }
            appendLine("  <s:Body>")
            appendLine(bodyXml.prependIndent("    "))
            appendLine("  </s:Body>")
            append("</s:Envelope>")
        }
    }

    private fun normalizeEndpoint(rawUrl: String, host: String, port: Int): String =
        LocalSubnetValidator.normalizeSubscriptionTransportUrl(rawUrl, host, port, lanPolicy).getOrThrow()

    private fun validateHostAndPort(host: String, port: Int) {
        if (!LocalSubnetValidator.isAllowedLanHost(host, lanPolicy)) {
            throw IllegalArgumentException("Host is not an allowed LAN IPv4 literal: $host")
        }
        if (port !in 1..65535) {
            throw IllegalArgumentException("ONVIF port out of range: $port")
        }
    }

    internal fun isAuthFault(fault: OnvifSoapFaultException): Boolean =
        isAuthFault(fault.code, fault.subcode, fault.reason)

    internal fun isAuthFault(fault: SoapParser.ParsedSoapFault): Boolean =
        isAuthFault(fault.code, fault.subcode, fault.reason)

    private fun isAuthFault(code: String?, subcode: String?, reason: String?): Boolean {
        val sub = subcode.orEmpty()
        val c = code.orEmpty()
        val r = reason.orEmpty()
        return sub.contains("FailedAuthentication", ignoreCase = true) ||
            sub.contains("NotAuthorized", ignoreCase = true) ||
            c.contains("NotAuthorized", ignoreCase = true) ||
            r.contains("FailedAuthentication", ignoreCase = true) ||
            r.contains("NotAuthorized", ignoreCase = true)
    }

    private fun isUnsupportedRtspVideoEncoding(encoding: String?): Boolean {
        val norm = encoding?.trim()?.uppercase(Locale.US) ?: return false
        return norm == "JPEG" || norm == "MJPEG" || norm == "MJPG"
    }

    private fun isH264Encoding(encoding: String?): Boolean {
        val norm = encoding?.trim()?.uppercase(Locale.US) ?: return false
        return norm == "H264" || norm == "H.264" || norm == "AVC"
    }

    private fun hostPortKey(host: String, port: Int): String = "$host:$port"

    private inline fun <T> runCatchingExceptCancel(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }

    companion object {
        const val CLOCK_RESYNC_RATE_LIMIT_MS = 60_000L
    }
}

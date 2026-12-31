/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import com.babycam.core.model.AlertTriggerEvent
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.TriggerType
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LocalSubnetValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OnvifEventSubscriber internal constructor(
    private val mediaPtzClient: OnvifMediaPtzClient,
    private val baseHttpClient: OkHttpClient,
    private val pullParserProvider: PullParserProvider,
    private val clockProvider: ClockProvider,
    private val monotonicClock: MonotonicClock,
    private val lanPolicy: LanPolicy = LanPolicy(),
    private val jitterMultiplierProvider: () -> Double,
    private val earlyEofFloorMs: Long = EARLY_EOF_FLOOR_MS,
    private val minBackoffMs: Long = MIN_BACKOFF_MS
) {
    constructor(
        mediaPtzClient: OnvifMediaPtzClient,
        baseHttpClient: OkHttpClient,
        pullParserProvider: PullParserProvider,
        clockProvider: ClockProvider,
        monotonicClock: MonotonicClock,
        lanPolicy: LanPolicy = LanPolicy()
    ) : this(
        mediaPtzClient = mediaPtzClient,
        baseHttpClient = baseHttpClient,
        pullParserProvider = pullParserProvider,
        clockProvider = clockProvider,
        monotonicClock = monotonicClock,
        lanPolicy = lanPolicy,
        jitterMultiplierProvider = { ThreadLocalRandom.current().nextDouble(0.85, 1.15) },
        earlyEofFloorMs = EARLY_EOF_FLOOR_MS,
        minBackoffMs = MIN_BACKOFF_MS
    )

    private data class ActiveSubscription(
        val transportUrl: String,
        val rawSubAddress: String,
        var grantedTtlMs: Long,
        var leaseStartElapsedMs: Long
    )

    suspend fun runLoop(
        camera: CameraConfig,
        password: String,
        debounceSeconds: Int,
        onMotionDetected: suspend (AlertTriggerEvent) -> Unit,
        onHealthChanged: (PullPointHealth) -> Unit,
        wifiReconnectSignal: Flow<Unit>
    ) {
        if (!LocalSubnetValidator.isAllowedLanHost(camera.host, lanPolicy) ||
            camera.onvifPort !in 1..65535
        ) {
            onHealthChanged(PullPointHealth.Unsupported("Invalid LAN host or ONVIF port"))
            return
        }

        val wifiWakeupChannel = Channel<Unit>(Channel.CONFLATED)
        val backoffResetRequested = AtomicBoolean(false)

        coroutineScope {
            val wifiJob = launch {
                wifiReconnectSignal.collect {
                    backoffResetRequested.set(true)
                    wifiWakeupChannel.trySend(Unit)
                }
            }

            var activeSub: ActiveSubscription? = null
            var lastMotionState: Boolean? = null
            var lastEmittedMotionElapsedMs: Long? = null
            var attempt = 0

            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (backoffResetRequested.compareAndSet(true, false)) {
                        attempt = 0
                    }

                    try {
                        val sub = activeSub ?: createSubscription(camera, password).also {
                            activeSub = it
                            lastMotionState = null
                            attempt = 0
                        }

                        val pullTimeoutMs = (sub.grantedTtlMs / 3L)
                            .coerceIn(MIN_PULL_TIMEOUT_MS, MAX_PULL_TIMEOUT_MS)
                        val elapsedSinceLeaseMs = monotonicClock.elapsedRealtimeMs() - sub.leaseStartElapsedMs
                        val renewThresholdMs = maxOf(
                            sub.grantedTtlMs / 2L,
                            sub.grantedTtlMs - pullTimeoutMs - 5_000L
                        )

                        if (sub.grantedTtlMs < SHORT_LEASE_RECREATE_MS &&
                            elapsedSinceLeaseMs >= sub.grantedTtlMs / 2L
                        ) {
                            val oldSub = activeSub
                            activeSub = null
                            if (oldSub != null) {
                                bestEffortUnsubscribe(camera, password, oldSub)
                            }
                            continue
                        }

                        if (elapsedSinceLeaseMs >= renewThresholdMs) {
                            val renewed = renewSubscription(camera, password, sub)
                            if (!renewed) {
                                val oldSub = activeSub
                                activeSub = null
                                if (oldSub != null) {
                                    bestEffortUnsubscribe(camera, password, oldSub)
                                }
                                continue
                            }
                        }

                        val pollStartMs = monotonicClock.elapsedRealtimeMs()
                        val pullResponse = pullMessages(camera, password, sub, pullTimeoutMs)
                        val pollDoneMs = monotonicClock.elapsedRealtimeMs()
                        onHealthChanged(PullPointHealth.Connected(pollDoneMs))

                        var batchRisingEdge = false
                        for (msg in pullResponse.messages) {
                            if (!isMotionTopic(msg.topic)) continue
                            val rawValue = msg.dataItems.entries
                                .firstOrNull { (k, _) ->
                                    k.equals("IsMotion", ignoreCase = true) ||
                                        k.equals("State", ignoreCase = true)
                                }?.value
                            val parsedBool = parseOnvifBoolean(rawValue) ?: continue

                            val propOp = msg.propertyOperation
                            if (propOp.equals("Initialized", ignoreCase = true)) {
                                // Seed-only: zero alert on initial state dump
                                lastMotionState = parsedBool
                            } else {
                                val isChangedOp = propOp.equals("Changed", ignoreCase = true)
                                val risingFromFalse = lastMotionState == false
                                val initialChangedTrue = lastMotionState == null && isChangedOp
                                if ((risingFromFalse || initialChangedTrue) && parsedBool) {
                                    batchRisingEdge = true
                                }
                                lastMotionState = parsedBool
                            }
                        }

                        if (batchRisingEdge) {
                            val nowMono = monotonicClock.elapsedRealtimeMs()
                            val debounceMs = debounceSeconds.coerceIn(1, 60) * 1_000L
                            val lastEmitted = lastEmittedMotionElapsedMs
                            if (lastEmitted == null || (nowMono - lastEmitted) >= debounceMs) {
                                lastEmittedMotionElapsedMs = nowMono
                                onMotionDetected(
                                    AlertTriggerEvent(
                                        eventId = UUID.randomUUID().toString(),
                                        cameraId = camera.id,
                                        triggerType = TriggerType.ONVIF_MOTION,
                                        timestamp = clockProvider.now(),
                                        summary = "${camera.displayName}: Motion detected"
                                    )
                                )
                            }
                        }

                        val callElapsedMs = (pollDoneMs - pollStartMs).coerceAtLeast(0L)
                        if (callElapsedMs < earlyEofFloorMs) {
                            delay(earlyEofFloorMs - callElapsedMs)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (fault: OnvifSoapFaultException) {
                        if (isActionNotSupportedFault(fault)) {
                            activeSub = null
                            onHealthChanged(
                                PullPointHealth.Unsupported(
                                    fault.reason ?: fault.subcode ?: "ActionNotSupported"
                                )
                            )
                            return@coroutineScope
                        }
                        val oldSub = activeSub
                        activeSub = null
                        if (oldSub != null && !isMissingSubscriptionFault(fault)) {
                            bestEffortUnsubscribe(camera, password, oldSub)
                        }
                        attempt++
                        onHealthChanged(
                            PullPointHealth.Reconnecting(
                                attempt = attempt,
                                reason = fault.subcode ?: fault.reason ?: "SOAP fault"
                            )
                        )
                        val delayMs = computeBackoffMs(attempt)
                        interruptibleBackoffDelay(delayMs, wifiWakeupChannel, backoffResetRequested)
                    } catch (auth: OnvifAuthException) {
                        activeSub = null
                        attempt++
                        onHealthChanged(
                            PullPointHealth.AuthOrClockError(auth.message ?: "Authentication failed")
                        )
                        val delayMs = computeBackoffMs(attempt)
                        interruptibleBackoffDelay(delayMs, wifiWakeupChannel, backoffResetRequested)
                    } catch (err: Throwable) {
                        val oldSub = activeSub
                        activeSub = null
                        if (oldSub != null) {
                            bestEffortUnsubscribe(camera, password, oldSub)
                        }
                        attempt++
                        onHealthChanged(
                            PullPointHealth.Reconnecting(
                                attempt = attempt,
                                reason = err.message ?: err::class.simpleName ?: "Connection error"
                            )
                        )
                        val delayMs = computeBackoffMs(attempt)
                        interruptibleBackoffDelay(delayMs, wifiWakeupChannel, backoffResetRequested)
                    }
                }
            } finally {
                wifiJob.cancel()
                wifiWakeupChannel.close()
                val subToClose = activeSub
                withContext(NonCancellable) {
                    if (subToClose != null) {
                        bestEffortUnsubscribe(camera, password, subToClose)
                    }
                    onHealthChanged(PullPointHealth.Paused)
                }
            }
        }
    }

    private suspend fun createSubscription(
        camera: CameraConfig,
        password: String
    ): ActiveSubscription {
        val eventUrl = mediaPtzClient.getCachedEventServiceUrl(camera.host, camera.onvifPort)
        val soapClient = baseHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(3_000L, TimeUnit.MILLISECONDS)
            .readTimeout(5_000L, TimeUnit.MILLISECONDS)
            .build()

        val headerExtra = buildWsaHeaders(
            toUrl = eventUrl,
            action = ACTION_CREATE_PULLPOINT
        )
        val bodyXml = """
            <tev:CreatePullPointSubscription xmlns:tev="http://www.onvif.org/ver10/events/wsdl">
              <tev:InitialTerminationTime>PT2M</tev:InitialTerminationTime>
            </tev:CreatePullPointSubscription>
        """.trimIndent()

        val responseXml = mediaPtzClient.executeAuthenticatedSoap(
            client = soapClient,
            host = camera.host,
            port = camera.onvifPort,
            url = eventUrl,
            soapAction = ACTION_CREATE_PULLPOINT,
            bodyXml = bodyXml,
            username = camera.username,
            password = password,
            initialOffsetMs = camera.clockOffsetMs,
            headerExtraXml = headerExtra
        )

        val parsed = SoapParser.parseCreatePullPointSubscription(pullParserProvider, responseXml)
        val rawSubAddr = parsed.subscriptionAddress
            ?: throw IOException("CreatePullPointSubscription missing SubscriptionReference/Address")
        val transportUrl = LocalSubnetValidator.normalizeSubscriptionTransportUrl(
            subAddress = rawSubAddr,
            cameraHost = camera.host,
            cameraPort = camera.onvifPort,
            policy = lanPolicy
        ).getOrThrow()

        val grantedTtlMs = computeGrantedTtlMs(parsed.currentTime, parsed.terminationTime)
        return ActiveSubscription(
            transportUrl = transportUrl,
            rawSubAddress = rawSubAddr,
            grantedTtlMs = grantedTtlMs,
            leaseStartElapsedMs = monotonicClock.elapsedRealtimeMs()
        )
    }

    private suspend fun pullMessages(
        camera: CameraConfig,
        password: String,
        sub: ActiveSubscription,
        pullTimeoutMs: Long
    ): SoapParser.ParsedPullMessages {
        val pullClient = baseHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(3_000L, TimeUnit.MILLISECONDS)
            .readTimeout(pullTimeoutMs + READ_TIMEOUT_MARGIN_MS, TimeUnit.MILLISECONDS)
            .build()

        val headerExtra = buildWsaHeaders(
            toUrl = sub.rawSubAddress,
            action = ACTION_PULL_MESSAGES
        )
        val bodyXml = """
            <tev:PullMessages xmlns:tev="http://www.onvif.org/ver10/events/wsdl">
              <tev:Timeout>${formatIsoDuration(pullTimeoutMs)}</tev:Timeout>
              <tev:MessageLimit>$MESSAGE_LIMIT</tev:MessageLimit>
            </tev:PullMessages>
        """.trimIndent()

        val responseXml = mediaPtzClient.executeAuthenticatedSoap(
            client = pullClient,
            host = camera.host,
            port = camera.onvifPort,
            url = sub.transportUrl,
            soapAction = ACTION_PULL_MESSAGES,
            bodyXml = bodyXml,
            username = camera.username,
            password = password,
            initialOffsetMs = camera.clockOffsetMs,
            headerExtraXml = headerExtra
        )
        return SoapParser.parsePullMessagesResponse(pullParserProvider, responseXml)
    }

    private suspend fun renewSubscription(
        camera: CameraConfig,
        password: String,
        sub: ActiveSubscription
    ): Boolean {
        val renewClient = baseHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(3_000L, TimeUnit.MILLISECONDS)
            .readTimeout(5_000L, TimeUnit.MILLISECONDS)
            .build()

        val headerExtra = buildWsaHeaders(
            toUrl = sub.rawSubAddress,
            action = ACTION_RENEW
        )
        val bodyXml = """
            <wsnt:Renew xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2">
              <wsnt:TerminationTime>PT2M</wsnt:TerminationTime>
            </wsnt:Renew>
        """.trimIndent()

        return try {
            val responseXml = mediaPtzClient.executeAuthenticatedSoap(
                client = renewClient,
                host = camera.host,
                port = camera.onvifPort,
                url = sub.transportUrl,
                soapAction = ACTION_RENEW,
                bodyXml = bodyXml,
                username = camera.username,
                password = password,
                initialOffsetMs = camera.clockOffsetMs,
                headerExtraXml = headerExtra
            )
            val (curTime, termTime) = SoapParser.parseRenewResponse(pullParserProvider, responseXml)
            sub.grantedTtlMs = computeGrantedTtlMs(curTime, termTime)
            sub.leaseStartElapsedMs = monotonicClock.elapsedRealtimeMs()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (fault: OnvifSoapFaultException) {
            if (isActionNotSupportedFault(fault) || isMissingSubscriptionFault(fault)) {
                false
            } else {
                throw fault
            }
        }
    }

    private suspend fun bestEffortUnsubscribe(
        camera: CameraConfig,
        password: String,
        sub: ActiveSubscription
    ) {
        withContext(NonCancellable) {
            withTimeoutOrNull(UNSUBSCRIBE_TIMEOUT_MS) {
                runCatching {
                    val unsubClient = baseHttpClient.newBuilder()
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .connectTimeout(1_000L, TimeUnit.MILLISECONDS)
                        .readTimeout(1_200L, TimeUnit.MILLISECONDS)
                        .build()
                    val headerExtra = buildWsaHeaders(
                        toUrl = sub.rawSubAddress,
                        action = ACTION_UNSUBSCRIBE
                    )
                    mediaPtzClient.executeAuthenticatedSoap(
                        client = unsubClient,
                        host = camera.host,
                        port = camera.onvifPort,
                        url = sub.transportUrl,
                        soapAction = ACTION_UNSUBSCRIBE,
                        bodyXml = """<wsnt:Unsubscribe xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2"/>""",
                        username = camera.username,
                        password = password,
                        initialOffsetMs = camera.clockOffsetMs,
                        headerExtraXml = headerExtra
                    )
                }
            }
        }
    }

    private fun buildWsaHeaders(toUrl: String, action: String): String = """
        <wsa:Action s:mustUnderstand="1">${XmlHardening.escapeXml(action)}</wsa:Action>
        <wsa:MessageID>uuid:${UUID.randomUUID()}</wsa:MessageID>
        <wsa:To s:mustUnderstand="1">${XmlHardening.escapeXml(toUrl)}</wsa:To>
    """.trimIndent()

    private suspend fun interruptibleBackoffDelay(
        delayMs: Long,
        wifiWakeupChannel: Channel<Unit>,
        backoffResetRequested: AtomicBoolean
    ) {
        if (delayMs <= 0L) return
        if (backoffResetRequested.compareAndSet(true, false)) return
        coroutineScope {
            val sleepJob = launch { delay(delayMs) }
            val wakeJob = launch {
                wifiWakeupChannel.receiveCatching()
                sleepJob.cancel()
            }
            sleepJob.join()
            wakeJob.cancel()
        }
        backoffResetRequested.set(false)
    }

    internal fun computeBackoffMs(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 5)
        val raw = (minBackoffMs shl shift).coerceAtMost(MAX_BACKOFF_MS)
        val jittered = (raw * jitterMultiplierProvider()).toLong()
        return jittered.coerceIn(minBackoffMs, MAX_BACKOFF_MS)
    }

    internal fun computeGrantedTtlMs(currentTime: Instant?, terminationTime: Instant?): Long {
        if (currentTime != null && terminationTime != null) {
            val millis = Duration.between(currentTime, terminationTime).toMillis()
            if (millis > 0L) return millis
        }
        return FALLBACK_GRANTED_TTL_MS
    }

    internal fun isMotionTopic(topic: String?): Boolean {
        if (topic.isNullOrBlank()) return false
        val normalized = topic.trim()
            .split('/')
            .map { it.trim().substringAfter(':') }
            .filter { it.isNotEmpty() }
            .joinToString("/")
        if (normalized.isEmpty()) return false
        return MOTION_TOPIC_SUFFIXES.any { suffix ->
            normalized.equals(suffix, ignoreCase = true) ||
                normalized.endsWith("/$suffix", ignoreCase = true)
        }
    }

    internal fun parseOnvifBoolean(raw: String?): Boolean? {
        return when (raw?.trim()?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

    private fun isActionNotSupportedFault(fault: OnvifSoapFaultException): Boolean {
        val sub = fault.subcode.orEmpty()
        val reason = fault.reason.orEmpty()
        return sub.contains("ActionNotSupported", ignoreCase = true) ||
            reason.contains("ActionNotSupported", ignoreCase = true)
    }

    private fun isMissingSubscriptionFault(fault: OnvifSoapFaultException): Boolean {
        val sub = fault.subcode.orEmpty()
        return sub.contains("NoSuchResource", ignoreCase = true) ||
            sub.contains("DestinationUnreachable", ignoreCase = true) ||
            sub.contains("ResourceUnknown", ignoreCase = true)
    }

    private fun formatIsoDuration(millis: Long): String {
        val secs = (millis / 1_000L).coerceAtLeast(1L)
        return "PT${secs}S"
    }

    companion object {
        const val MESSAGE_LIMIT = 32
        const val EARLY_EOF_FLOOR_MS = 1_000L
        const val MIN_PULL_TIMEOUT_MS = 2_000L
        const val MAX_PULL_TIMEOUT_MS = 30_000L
        const val READ_TIMEOUT_MARGIN_MS = 10_000L
        const val SHORT_LEASE_RECREATE_MS = 15_000L
        const val FALLBACK_GRANTED_TTL_MS = 60_000L
        const val UNSUBSCRIBE_TIMEOUT_MS = 1_500L
        const val MIN_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 60_000L

        const val ACTION_CREATE_PULLPOINT =
            "http://www.onvif.org/ver10/events/wsdl/EventPortType/CreatePullPointSubscriptionRequest"
        const val ACTION_PULL_MESSAGES =
            "http://www.onvif.org/ver10/events/wsdl/PullPointSubscription/PullMessagesRequest"
        const val ACTION_RENEW =
            "http://www.onvif.org/ver10/events/wsdl/SubscriptionManager/RenewRequest"
        const val ACTION_UNSUBSCRIBE =
            "http://www.onvif.org/ver10/events/wsdl/SubscriptionManager/UnsubscribeRequest"

        val MOTION_TOPIC_SUFFIXES = listOf(
            "VideoAnalytics/MotionDetection",
            "RuleEngine/CellMotionDetector/Motion",
            "CellMotionDetector/Motion",
            "RuleEngine/MotionRegionDetector/Motion",
            "VideoSource/MotionAlarm"
        )
    }
}

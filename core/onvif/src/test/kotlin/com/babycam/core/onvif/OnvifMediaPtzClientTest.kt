/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import com.babycam.core.model.CameraConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OnvifMediaPtzClientTest {

    private lateinit var server: MockWebServer
    private lateinit var baseHttpClient: OkHttpClient
    private lateinit var clock: FakeClockProvider

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        baseHttpClient = OkHttpClient.Builder().build()
        clock = FakeClockProvider(Instant.parse("2026-12-30T14:30:00Z"))
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `getSystemDateAndTime prefers UTCDateTime and falls back to LocalDateTime plus POSIX TZ`() = runTest {
        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )

        // 1. Fixture has UTCDateTime = 2026-12-30T14:30:45Z; phone clock = 14:30:00Z -> +45_000 ms
        server.enqueue(MockResponse().setResponseCode(200).setBody(TestFixtures.load("tapo_get_system_date_time.xml")))
        val utcOffset = client.getSystemDateAndTime("127.0.0.1", server.port).getOrThrow()
        assertEquals(45_000L, utcOffset)

        // 2. LocalDateTime + POSIX TZ EST5 (no DST): local 09:30:00 EST5 == 14:30:00Z -> 0 ms
        val localEstXml = """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                        xmlns:tds="http://www.onvif.org/ver10/device/wsdl"
                        xmlns:tt="http://www.onvif.org/ver10/schema">
              <s:Body>
                <tds:GetSystemDateAndTimeResponse>
                  <tds:SystemDateAndTime>
                    <tt:DaylightSavings>false</tt:DaylightSavings>
                    <tt:TimeZone><tt:TZ>EST5</tt:TZ></tt:TimeZone>
                    <tt:LocalDateTime>
                      <tt:Time><tt:Hour>9</tt:Hour><tt:Minute>30</tt:Minute><tt:Second>0</tt:Second></tt:Time>
                      <tt:Date><tt:Year>2026</tt:Year><tt:Month>12</tt:Month><tt:Day>30</tt:Day></tt:Date>
                    </tt:LocalDateTime>
                  </tds:SystemDateAndTime>
                </tds:GetSystemDateAndTimeResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(localEstXml))
        val estOffset = client.getSystemDateAndTime("127.0.0.1", server.port).getOrThrow()
        assertEquals(0L, estOffset)

        // 3. LocalDateTime + POSIX TZ IST-5:30: local 20:01:00 IST == 14:31:00Z -> +60_000 ms
        val localIstXml = localEstXml
            .replace("EST5", "IST-5:30")
            .replace("<tt:Hour>9</tt:Hour>", "<tt:Hour>20</tt:Hour>")
            .replace("<tt:Minute>30</tt:Minute>", "<tt:Minute>1</tt:Minute>")
        server.enqueue(MockResponse().setResponseCode(200).setBody(localIstXml))
        val istOffset = client.getSystemDateAndTime("127.0.0.1", server.port).getOrThrow()
        assertEquals(60_000L, istOffset)
    }

    @Test
    fun `probeCamera parses Tapo fixtures ranks profiles verifies WS-Security and PTZ options`() = runTest {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val bodies = CopyOnWriteArrayList<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                val body = request.body.readUtf8()
                bodies.add(body)
                return when {
                    body.contains("GetSystemDateAndTime") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_system_date_time.xml"))
                    body.contains("GetServices") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_services.xml"))
                    body.contains("GetProfiles") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_profiles.xml"))
                    body.contains("GetStreamUri") && body.contains("profile_1") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_stream_uri.xml"))
                    body.contains("GetStreamUri") && body.contains("profile_2") ->
                        MockResponse().setBody(
                            TestFixtures.load("tapo_get_stream_uri.xml")
                                .replace("stream1", "stream2")
                        )
                    body.contains("GetConfigurationOptions") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_ptz_options.xml"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )

        val result = client.probeCamera("127.0.0.1", server.port, "cam&user<1>", "pass&123").getOrThrow()

        assertEquals(45_000L, result.clockOffsetMs)
        assertEquals("rtsp://192.168.1.50:554/stream1", result.mainStreamUri)
        assertEquals("rtsp://192.168.1.50:554/stream2", result.subStreamUri)
        assertEquals("profile_1", result.mainProfileToken)
        assertEquals("profile_2", result.subProfileToken)
        assertTrue(result.ptzSupported)
        assertEquals("profile_1", result.ptzProfileToken)
        assertTrue(result.ptzTimeoutSupported)
        assertEquals(-1f, result.ptzPanMin)
        assertEquals(1f, result.ptzPanMax)
        assertEquals(-1f, result.ptzTiltMin)
        assertEquals(1f, result.ptzTiltMax)
        assertTrue(result.onvifMotionSupported)

        // Verify WS-Security attributes, XML escaping on Username, and PasswordDigest math
        assertTrue(bodies.all { it.startsWith("""<?xml version="1.0" encoding="UTF-8"?>""") })
        val authedBody = bodies[1]
        assertTrue(authedBody.contains("<wsse:Username>cam&amp;user&lt;1&gt;</wsse:Username>"))
        assertTrue(authedBody.contains("oasis-200401-wss-username-token-profile-1.0#PasswordDigest"))
        assertTrue(authedBody.contains("oasis-200401-wss-soap-message-security-1.0#Base64Binary"))
        val nonceB64 = Regex("""<wsse:Nonce[^>]*>([^<]+)</wsse:Nonce>""").find(authedBody)!!.groupValues[1]
        val created = Regex("""<wsu:Created>([^<]+)</wsu:Created>""").find(authedBody)!!.groupValues[1]
        val digestB64 = Regex("""<wsse:Password[^>]*>([^<]+)</wsse:Password>""").find(authedBody)!!.groupValues[1]
        assertEquals("2026-12-30T14:30:45Z", created)
        val expectedDigest = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest(
                Base64.getDecoder().decode(nonceB64) +
                    created.toByteArray(Charsets.UTF_8) +
                    "pass&123".toByteArray(Charsets.UTF_8)
            )
        )
        assertEquals(expectedDigest, digestB64)
    }

    @Test
    fun `probeCamera supports Media2 tr2 and GetCapabilities fallback`() = runTest {
        val bodies = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                bodies.add(body)
                return when {
                    body.contains("GetSystemDateAndTime") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_system_date_time.xml"))
                    body.contains("GetServices") ->
                        MockResponse().setBody(
                            """
                            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                                        xmlns:tds="http://www.onvif.org/ver10/device/wsdl">
                              <s:Body>
                                <tds:GetServicesResponse>
                                  <tds:Service>
                                    <tds:Namespace>http://www.onvif.org/ver20/media/wsdl</tds:Namespace>
                                    <tds:XAddr>http://192.168.1.50:2020/onvif/media2_service</tds:XAddr>
                                  </tds:Service>
                                </tds:GetServicesResponse>
                              </s:Body>
                            </s:Envelope>
                            """.trimIndent()
                        )
                    body.contains("tr2:GetProfiles") ->
                        MockResponse().setBody(
                            """
                            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                                        xmlns:tr2="http://www.onvif.org/ver20/media/wsdl"
                                        xmlns:tt="http://www.onvif.org/ver10/schema">
                              <s:Body>
                                <tr2:GetProfilesResponse>
                                  <tr2:Profiles token="m2_main">
                                    <tr2:Configurations>
                                      <tr2:VideoEncoder>
                                        <tt:Resolution><tt:Width>1920</tt:Width><tt:Height>1080</tt:Height></tt:Resolution>
                                      </tr2:VideoEncoder>
                                    </tr2:Configurations>
                                  </tr2:Profiles>
                                </tr2:GetProfilesResponse>
                              </s:Body>
                            </s:Envelope>
                            """.trimIndent()
                        )
                    body.contains("tr2:GetStreamUri") -> {
                        assertFalse(body.contains("StreamSetup"))
                        MockResponse().setBody(
                            """
                            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                                        xmlns:tr2="http://www.onvif.org/ver20/media/wsdl">
                              <s:Body>
                                <tr2:GetStreamUriResponse>
                                  <tr2:Uri>rtsp://192.168.1.50:554/h264_main</tr2:Uri>
                                </tr2:GetStreamUriResponse>
                              </s:Body>
                            </s:Envelope>
                            """.trimIndent()
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )

        val res = client.probeCamera("127.0.0.1", server.port, "u", "p").getOrThrow()
        assertEquals("rtsp://192.168.1.50:554/h264_main", res.mainStreamUri)
        assertEquals("m2_main", res.mainProfileToken)
        assertFalse(res.ptzSupported)
        assertFalse(res.onvifMotionSupported)
    }

    @Test
    fun `probeCamera falls back to GetCapabilities and HTTP Digest when GetServices is unsupported`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (body.contains("GetSystemDateAndTime")) {
                    return MockResponse().setBody(TestFixtures.load("tapo_get_system_date_time.xml"))
                }
                val auth = request.getHeader("Authorization")
                if (auth == null || !auth.startsWith("Digest ")) {
                    return MockResponse()
                        .setResponseCode(401)
                        .addHeader("WWW-Authenticate", """Digest realm="cam", qop="auth", nonce="abc123", algorithm=MD5""")
                }
                return when {
                    body.contains("GetServices") ->
                        MockResponse().setResponseCode(500).setBody(TestFixtures.load("tapo_fault_action_not_supported.xml"))
                    body.contains("GetCapabilities") ->
                        MockResponse().setBody(
                            """
                            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                                        xmlns:tds="http://www.onvif.org/ver10/device/wsdl"
                                        xmlns:tt="http://www.onvif.org/ver10/schema">
                              <s:Body>
                                <tds:GetCapabilitiesResponse>
                                  <tds:Capabilities>
                                    <tt:Events>
                                      <tt:XAddr>http://192.168.1.50:2020/onvif/event_service</tt:XAddr>
                                      <tt:WSPullPointSupport>false</tt:WSPullPointSupport>
                                    </tt:Events>
                                    <tt:Media>
                                      <tt:XAddr>http://192.168.1.50:2020/onvif/media_service</tt:XAddr>
                                    </tt:Media>
                                  </tds:Capabilities>
                                </tds:GetCapabilitiesResponse>
                              </s:Body>
                            </s:Envelope>
                            """.trimIndent()
                        )
                    body.contains("GetProfiles") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_profiles.xml"))
                    body.contains("GetStreamUri") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_stream_uri.xml"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val res = client.probeCamera("127.0.0.1", server.port, "u", "p").getOrThrow()
        assertEquals("rtsp://192.168.1.50:554/stream1", res.mainStreamUri)
        assertFalse(res.onvifMotionSupported)
    }

    @Test
    fun `rate-limits 60s clock resync on 401 and FailedAuthentication`() = runTest {
        val dateTimeCalls = AtomicInteger(0)
        val stopCalls = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("GetSystemDateAndTime") -> {
                        dateTimeCalls.incrementAndGet()
                        MockResponse().setBody(TestFixtures.load("tapo_get_system_date_time.xml"))
                    }
                    body.contains("tptz:Stop") -> {
                        val n = stopCalls.incrementAndGet()
                        if (n == 1) {
                            // First Stop fails with FailedAuthentication -> triggers resync + retry
                            MockResponse().setResponseCode(500).setBody(
                                """
                                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                                            xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd">
                                  <s:Body>
                                    <s:Fault>
                                      <s:Code><s:Value>s:Sender</s:Value><s:Subcode><s:Value>wsse:FailedAuthentication</s:Value></s:Subcode></s:Code>
                                      <s:Reason><s:Text>Expired</s:Text></s:Reason>
                                    </s:Fault>
                                  </s:Body>
                                </s:Envelope>
                                """.trimIndent()
                            )
                        } else if (n == 2) {
                            MockResponse().setResponseCode(200).setBody("<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\"><s:Body><tptz:StopResponse xmlns:tptz=\"http://www.onvif.org/ver20/ptz/wsdl\"/></s:Body></s:Envelope>")
                        } else {
                            // Later 401 within 60s must NOT resync
                            MockResponse().setResponseCode(401)
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val cam = samplePtzCamera()

        // Resync happens once and retry succeeds
        assertTrue(client.stopPtz(cam, "pass").isSuccess)
        assertEquals(1, dateTimeCalls.get())

        // 10s later (< 60s), another 401 must NOT invoke GetSystemDateAndTime again
        clock.currentInstant = clock.currentInstant.plusSeconds(10)
        val res2 = client.stopPtz(cam, "pass")
        assertTrue(res2.isFailure)
        assertEquals(1, dateTimeCalls.get())

        // 65s later (>= 60s), resync is allowed again
        clock.currentInstant = clock.currentInstant.plusSeconds(65)
        client.stopPtz(cam, "pass")
        assertEquals(2, dateTimeCalls.get())
    }

    @Test
    fun `rejects oversized over 256KB and DOCTYPE or ENTITY payloads before invoking XmlPullParser`() = runTest {
        val parserInvocations = AtomicInteger(0)
        val trackingParserProvider = PullParserProvider {
            parserInvocations.incrementAndGet()
            kxmlPullParserProvider().newPullParser()
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = trackingParserProvider,
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )

        // 1. <!DOCTYPE payload
        server.enqueue(
            MockResponse().setBody(
                """<?xml version="1.0"?><!doctype foo><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body/></s:Envelope>"""
            )
        )
        val docTypeRes = client.getSystemDateAndTime("127.0.0.1", server.port)
        assertTrue(docTypeRes.exceptionOrNull() is OnvifXmlSecurityException)
        assertEquals(0, parserInvocations.get())

        // 2. <!ENTITY payload
        server.enqueue(
            MockResponse().setBody(
                """<?xml version="1.0"?><!Entity lol "ha"><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body/></s:Envelope>"""
            )
        )
        val entityRes = client.getSystemDateAndTime("127.0.0.1", server.port)
        assertTrue(entityRes.exceptionOrNull() is OnvifXmlSecurityException)
        assertEquals(0, parserInvocations.get())

        // 3. > 256 KB payload
        val bigPayload = "<root>" + "A".repeat(260 * 1024) + "</root>"
        server.enqueue(MockResponse().setBody(bigPayload))
        val bigRes = client.getSystemDateAndTime("127.0.0.1", server.port)
        assertTrue(bigRes.exceptionOrNull() is OnvifXmlSecurityException)
        assertEquals(0, parserInvocations.get())
    }

    @Test
    fun `blocks HTTP 302 redirects and non-LAN hosts`() = runTest {
        val externalServer = MockWebServer().apply { start() }
        try {
            externalServer.enqueue(MockResponse().setBody("should never be called"))
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", "http://evil.example.com/steal")
            )

            val client = OnvifMediaPtzClient(
                baseHttpClient = baseHttpClient,
                pullParserProvider = kxmlPullParserProvider(),
                clockProvider = clock,
                lanPolicy = testLoopbackLanPolicy
            )
            val cam = samplePtzCamera()
            val res = client.continuousMove(cam, "pass", 0.5f, 0f)
            assertTrue(res.isFailure)
            assertEquals(0, externalServer.requestCount)

            // Non-LAN host rejected upfront
            val badHostRes = client.getSystemDateAndTime("8.8.8.8", 80)
            assertTrue(badHostRes.exceptionOrNull() is IllegalArgumentException)
        } finally {
            externalServer.shutdown()
        }
    }

    @Test
    fun `continuousMove omits Timeout on fault fallback and escapes ProfileToken`() = runTest {
        val bodies = CopyOnWriteArrayList<String>()
        val callCount = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                bodies.add(body)
                val n = callCount.incrementAndGet()
                return if (n == 1 && body.contains("<tptz:Timeout>")) {
                    MockResponse().setResponseCode(500).setBody(
                        """
                        <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                                    xmlns:ter="http://www.onvif.org/ver10/error">
                          <s:Body>
                            <s:Fault>
                              <s:Code><s:Value>s:Sender</s:Value><s:Subcode><s:Value>ter:InvalidArgVal</s:Value></s:Subcode></s:Code>
                              <s:Reason><s:Text>Timeout unsupported</s:Text></s:Reason>
                            </s:Fault>
                          </s:Body>
                        </s:Envelope>
                        """.trimIndent()
                    )
                } else {
                    MockResponse().setResponseCode(200).setBody(
                        """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><tptz:ContinuousMoveResponse xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"/></s:Body></s:Envelope>"""
                    )
                }
            }
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val cam = samplePtzCamera(profileToken = "prof&1\"'<>", timeoutSupported = true)

        assertTrue(client.continuousMove(cam, "pass", 2.0f, -2.0f).isSuccess)
        assertFalse(client.isPtzTimeoutSupported(cam.id))
        assertEquals(2, bodies.size)
        assertTrue(bodies[0].contains("<tptz:Timeout>PT2S</tptz:Timeout>"))
        assertFalse(bodies[1].contains("<tptz:Timeout>"))
        assertTrue(bodies[1].contains("prof&amp;1&quot;&apos;&lt;&gt;"))
        // Verify clamped pan/tilt
        assertTrue(bodies[1].contains("""x="1.0000" y="-1.0000""""))

        // Subsequent move also omits <tptz:Timeout> immediately
        assertTrue(client.continuousMove(cam, "pass", 0.5f, 0.25f).isSuccess)
        assertEquals(3, bodies.size)
        assertFalse(bodies[2].contains("<tptz:Timeout>"))
    }

    @Test
    fun `stopPtz cancels active ContinuousMove Call and retries Stop 3 times`() = runBlocking {
        val moveInFlight = CountDownLatch(1)
        val stopAttempts = AtomicInteger(0)
        val stopBodies = CopyOnWriteArrayList<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("ContinuousMove") -> {
                        moveInFlight.countDown()
                        // Stall long enough that stopPtz must cancel this Call
                        MockResponse().setHeadersDelay(5, TimeUnit.SECONDS).setBody("<ok/>")
                    }
                    body.contains("tptz:Stop") -> {
                        stopBodies.add(body)
                        val attempt = stopAttempts.incrementAndGet()
                        if (attempt < 3) {
                            MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><tptz:StopResponse xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"/></s:Body></s:Envelope>"""
                            )
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val cam = samplePtzCamera(timeoutSupported = false)

        val moveJob = async(Dispatchers.Default) { client.continuousMove(cam, "pass", 0.5f, 0f) }
        assertTrue(moveInFlight.await(2, TimeUnit.SECONDS))
        delay(20L)

        val stopResult = client.stopPtz(cam, "pass")
        assertTrue(stopResult.isSuccess)
        assertEquals(3, stopAttempts.get())
        assertTrue(stopBodies.all { it.contains("<tptz:PanTilt>true</tptz:PanTilt>") && it.contains("<tptz:Zoom>false</tptz:Zoom>") })

        val moveOutcome = moveJob.await()
        assertTrue(moveOutcome.isFailure)
    }

    @Test
    fun `probeCamera skips Tapo JPEG profile_3 stream8 and selects H264 profile_2 stream2`() = runTest {
        val tapo3ProfilesXml = """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                        xmlns:trt="http://www.onvif.org/ver10/media/wsdl"
                        xmlns:tt="http://www.onvif.org/ver10/schema">
              <s:Body>
                <trt:GetProfilesResponse>
                  <trt:Profiles token="profile_1">
                    <tt:VideoEncoderConfiguration token="vec_1">
                      <tt:Encoding>H264</tt:Encoding>
                      <tt:Resolution><tt:Width>1920</tt:Width><tt:Height>1080</tt:Height></tt:Resolution>
                      <tt:RateControl><tt:BitrateLimit>2048</tt:BitrateLimit></tt:RateControl>
                    </tt:VideoEncoderConfiguration>
                    <tt:PTZConfiguration token="ptz_1"/>
                  </trt:Profiles>
                  <trt:Profiles token="profile_2">
                    <tt:VideoEncoderConfiguration token="vec_2">
                      <tt:Encoding>H264</tt:Encoding>
                      <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution>
                      <tt:RateControl><tt:BitrateLimit>512</tt:BitrateLimit></tt:RateControl>
                    </tt:VideoEncoderConfiguration>
                  </trt:Profiles>
                  <trt:Profiles token="profile_3">
                    <tt:VideoEncoderConfiguration token="vec_3">
                      <tt:Encoding>JPEG</tt:Encoding>
                      <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution>
                      <tt:RateControl><tt:BitrateLimit>256</tt:BitrateLimit></tt:RateControl>
                    </tt:VideoEncoderConfiguration>
                  </trt:Profiles>
                </trt:GetProfilesResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("GetSystemDateAndTime") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_system_date_time.xml"))
                    body.contains("GetServices") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_services.xml"))
                    body.contains("GetProfiles") ->
                        MockResponse().setBody(tapo3ProfilesXml)
                    body.contains("GetStreamUri") && body.contains("profile_1") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_stream_uri.xml"))
                    body.contains("GetStreamUri") && body.contains("profile_2") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_stream_uri.xml").replace("stream1", "stream2"))
                    body.contains("GetStreamUri") && body.contains("profile_3") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_stream_uri.xml").replace("stream1", "stream8"))
                    body.contains("GetConfigurationOptions") ->
                        MockResponse().setBody(TestFixtures.load("tapo_get_ptz_options.xml"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val result = client.probeCamera("127.0.0.1", server.port, "cam_local", "pass123").getOrThrow()

        assertEquals("profile_1", result.mainProfileToken)
        assertEquals("rtsp://192.168.1.50:554/stream1", result.mainStreamUri)
        assertEquals("profile_2", result.subProfileToken)
        assertEquals("rtsp://192.168.1.50:554/stream2", result.subStreamUri)
    }

    @Test
    fun `E2 enforcement exposes zero preset home or patrol methods`() {
        val forbidden = listOf(
            "preset", "home", "tour", "patrol"
        )
        val methodNames = OnvifMediaPtzClient::class.java.methods.map { it.name.lowercase() }
        for (word in forbidden) {
            assertTrue(
                methodNames.none { it.contains(word) },
                "Forbidden PTZ method matching '$word' found on OnvifMediaPtzClient: $methodNames"
            )
        }
    }

    private fun samplePtzCamera(
        profileToken: String = "profile_1",
        timeoutSupported: Boolean = true
    ) = CameraConfig(
        id = "cam-1",
        displayName = "Nursery",
        enabled = true,
        host = "127.0.0.1",
        onvifPort = server.port,
        username = "admin",
        hasStoredPassword = true,
        mainStreamUri = "rtsp://127.0.0.1:554/stream1",
        subStreamUri = "rtsp://127.0.0.1:554/stream2",
        ptzSupported = true,
        ptzProfileToken = profileToken,
        ptzTimeoutSupported = timeoutSupported,
        ptzPanMin = -1f,
        ptzPanMax = 1f,
        ptzTiltMin = -1f,
        ptzTiltMax = 1f
    )
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import com.babycam.core.model.AlertTriggerEvent
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.TriggerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class OnvifEventSubscriberTest {

    private lateinit var server: MockWebServer
    private lateinit var baseHttpClient: OkHttpClient
    private lateinit var clock: FakeClockProvider
    private lateinit var monotonicClock: FakeMonotonicClock

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        baseHttpClient = OkHttpClient.Builder().build()
        clock = FakeClockProvider()
        monotonicClock = FakeMonotonicClock(elapsedMs = 10_000L)
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `PullPoint keeps verbatim wsa_To rewrites transport URL ignores Initialized and fires on Changed rising edge with debounce`() = runBlocking {
        val bodies = CopyOnWriteArrayList<String>()
        val pullStep = AtomicInteger(0)
        val renewDoneLatch = CountDownLatch(1)
        val unsubscribedLatch = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                bodies.add(body)
                return when {
                    body.contains("CreatePullPointSubscription") -> {
                        assertTrue(body.contains("<tev:InitialTerminationTime>PT2M</tev:InitialTerminationTime>"))
                        MockResponse().setBody(TestFixtures.load("tapo_pullpoint_create.xml"))
                    }
                    body.contains("PullMessages") -> {
                        // Must keep verbatim 127.0.0.1:2020 address with XML-escaped &amp; inside <wsa:To>
                        assertTrue(body.contains("<wsa:To s:mustUnderstand=\"1\">http://127.0.0.1:2020/onvif/event_service?Idx=0&amp;sub=1</wsa:To>"))
                        assertEquals("/onvif/event_service?Idx=0&sub=1", request.path)
                        assertTrue(body.contains("<tev:MessageLimit>32</tev:MessageLimit>"))

                        when (pullStep.incrementAndGet()) {
                            1 -> MockResponse().setBody(TestFixtures.load("tapo_pullpoint_initialized.xml"))
                            2 -> {
                                // Malformed value must preserve prior lastMotionState = false
                                MockResponse().setBody(
                                    TestFixtures.load("tapo_pullpoint_motion_changed.xml")
                                        .replace("""Value="true"""", """Value="malformed"""")
                                )
                            }
                            3 -> {
                                // Rising edge false -> true on prefix-less CellMotionDetector/Motion
                                MockResponse().setBody(TestFixtures.load("tapo_pullpoint_motion_changed.xml"))
                            }
                            4 -> {
                                // Duplicate true while already true -> must NOT emit
                                MockResponse().setBody(
                                    TestFixtures.load("tapo_pullpoint_motion_changed.xml")
                                        .replace("CellMotionDetector/Motion", "ns9:VideoAnalytics/MotionDetection")
                                        .replace("""Name="IsMotion"""", """Name="State"""")
                                )
                            }
                            5 -> {
                                // Reset to false
                                MockResponse().setBody(
                                    TestFixtures.load("tapo_pullpoint_motion_changed.xml")
                                        .replace("""Value="true"""", """Value="false"""")
                                )
                            }
                            6 -> {
                                // Second rising edge within 10s debounce -> suppressed!
                                MockResponse().setBody(
                                    TestFixtures.load("tapo_pullpoint_motion_changed.xml")
                                        .replace("CellMotionDetector/Motion", "tt:RuleEngine/MotionRegionDetector/Motion")
                                )
                            }
                            7 -> {
                                // Reset to false & advance clock past debounce
                                monotonicClock.elapsedMs += 15_000L
                                MockResponse().setBody(
                                    TestFixtures.load("tapo_pullpoint_motion_changed.xml")
                                        .replace("""Value="true"""", """Value="false"""")
                                )
                            }
                            8 -> {
                                // Third rising edge past debounce -> emitted!
                                MockResponse().setBody(
                                    TestFixtures.load("tapo_pullpoint_motion_changed.xml")
                                        .replace("CellMotionDetector/Motion", "VideoSource/MotionAlarm")
                                )
                            }
                            else -> {
                                // Trigger lease renewal check
                                monotonicClock.elapsedMs += 90_000L
                                MockResponse().setBody(
                                    TestFixtures.load("tapo_pullpoint_motion_changed.xml")
                                        .replace("""Value="true"""", """Value="false"""")
                                )
                            }
                        }
                    }
                    body.contains("wsnt:Renew") -> {
                        renewDoneLatch.countDown()
                        MockResponse().setBody(
                            """
                            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                                        xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2">
                              <s:Body>
                                <wsnt:RenewResponse>
                                  <wsnt:CurrentTime>2026-12-30T14:31:30Z</wsnt:CurrentTime>
                                  <wsnt:TerminationTime>2026-12-30T14:33:30Z</wsnt:TerminationTime>
                                </wsnt:RenewResponse>
                              </s:Body>
                            </s:Envelope>
                            """.trimIndent()
                        )
                    }
                    body.contains("wsnt:Unsubscribe") -> {
                        unsubscribedLatch.countDown()
                        MockResponse().setBody(
                            """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><wsnt:UnsubscribeResponse xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2"/></s:Body></s:Envelope>"""
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val mediaPtz = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val subscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtz,
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            monotonicClock = monotonicClock,
            lanPolicy = testLoopbackLanPolicy,
            jitterMultiplierProvider = { 1.0 },
            earlyEofFloorMs = 0L
        )

        val events = CopyOnWriteArrayList<AlertTriggerEvent>()
        val healthHistory = CopyOnWriteArrayList<PullPointHealth>()

        val job = launch(Dispatchers.Default) {
            subscriber.runLoop(
                camera = sampleCamera(),
                password = "pass",
                debounceSeconds = 10,
                onMotionDetected = { events.add(it) },
                onHealthChanged = { healthHistory.add(it) },
                wifiReconnectSignal = emptyFlow()
            )
        }

        assertTrue(renewDoneLatch.await(5, TimeUnit.SECONDS))
        // Let the loop settle back into PullMessages after Renew before cancelling
        delay(50L)
        job.cancelAndJoin()

        assertTrue(unsubscribedLatch.await(2, TimeUnit.SECONDS))
        assertTrue(bodies.all { it.startsWith("""<?xml version="1.0" encoding="UTF-8"?>""") })
        assertEquals(2, events.size)
        assertTrue(events.all { it.triggerType == TriggerType.ONVIF_MOTION && it.cameraId == "cam-1" })
        assertTrue(healthHistory.any { it is PullPointHealth.Connected })
        assertEquals(PullPointHealth.Paused, healthHistory.last())
    }

    @Test
    fun `HTTP 500 ActionNotSupported transitions to PullPointHealth Unsupported and stops retrying`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody(TestFixtures.load("tapo_fault_action_not_supported.xml"))
        )

        val mediaPtz = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val subscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtz,
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            monotonicClock = monotonicClock,
            lanPolicy = testLoopbackLanPolicy
        )

        val healthStates = CopyOnWriteArrayList<PullPointHealth>()
        subscriber.runLoop(
            camera = sampleCamera(),
            password = "pass",
            debounceSeconds = 10,
            onMotionDetected = {},
            onHealthChanged = { healthStates.add(it) },
            wifiReconnectSignal = emptyFlow()
        )

        assertTrue(healthStates.any { it is PullPointHealth.Unsupported })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `enforces 1000ms early-EOF flood floor on instant empty responses`() = runTest {
        server.enqueue(MockResponse().setBody(TestFixtures.load("tapo_pullpoint_create.xml")))
        val emptyPullXml = """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
                        xmlns:tev="http://www.onvif.org/ver10/events/wsdl">
              <s:Body>
                <tev:PullMessagesResponse>
                  <tev:CurrentTime>2026-12-30T14:30:05Z</tev:CurrentTime>
                  <tev:TerminationTime>2026-12-30T14:32:00Z</tev:TerminationTime>
                </tev:PullMessagesResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        repeat(5) { server.enqueue(MockResponse().setBody(emptyPullXml)) }

        val mediaPtz = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val subscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtz,
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            monotonicClock = monotonicClock,
            lanPolicy = testLoopbackLanPolicy
        )

        val startVirtualMs = testScheduler.currentTime
        val job = launch {
            subscriber.runLoop(
                camera = sampleCamera(),
                password = "pass",
                debounceSeconds = 10,
                onMotionDetected = {},
                onHealthChanged = {},
                wifiReconnectSignal = emptyFlow()
            )
        }

        // Advance virtual time cleanly across 2.5 seconds; floor should keep poll count bounded to <= 3
        delay(2_500L)
        job.cancelAndJoin()
        val elapsedVirtual = testScheduler.currentTime - startVirtualMs
        assertTrue(elapsedVirtual >= 2_500L)
        // Create (1) + at most 3 PullMessages (at t=0, t=1000, t=2000) + Unsubscribe (1) <= 5
        assertTrue(server.requestCount <= 5, "Expected flood floor to cap requests, got ${server.requestCount}")
    }

    @Test
    fun `wifiReconnectSignal immediately resets backoff and wakes loop`() = runBlocking {
        val createAttempt = AtomicInteger(0)
        val reconnectingLatch = CountDownLatch(1)
        val connectedLatch = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("CreatePullPointSubscription") -> {
                        val n = createAttempt.incrementAndGet()
                        if (n == 1) {
                            MockResponse().setResponseCode(503)
                        } else {
                            MockResponse().setBody(TestFixtures.load("tapo_pullpoint_create.xml"))
                        }
                    }
                    body.contains("PullMessages") -> {
                        MockResponse().setBody(TestFixtures.load("tapo_pullpoint_initialized.xml"))
                    }
                    else -> MockResponse().setResponseCode(200).setBody("<ok/>")
                }
            }
        }

        val mediaPtz = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        // Use a long 10s minBackoff so we can prove wifiReconnectSignal wakes it in < 1s
        val subscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtz,
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            monotonicClock = monotonicClock,
            lanPolicy = testLoopbackLanPolicy,
            jitterMultiplierProvider = { 1.0 },
            earlyEofFloorMs = 0L,
            minBackoffMs = 10_000L
        )

        val wifiReconnect = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val healthStates = CopyOnWriteArrayList<PullPointHealth>()

        val job = launch(Dispatchers.Default) {
            subscriber.runLoop(
                camera = sampleCamera(),
                password = "pass",
                debounceSeconds = 10,
                onMotionDetected = {},
                onHealthChanged = {
                    healthStates.add(it)
                    if (it is PullPointHealth.Reconnecting && it.attempt == 1) {
                        reconnectingLatch.countDown()
                    }
                    if (it is PullPointHealth.Connected) {
                        connectedLatch.countDown()
                    }
                },
                wifiReconnectSignal = wifiReconnect
            )
        }

        assertTrue(reconnectingLatch.await(2, TimeUnit.SECONDS))
        delay(20L)
        assertTrue(healthStates.any { it is PullPointHealth.Reconnecting && it.attempt == 1 })

        val emitTimeMs = System.currentTimeMillis()
        wifiReconnect.emit(Unit)
        assertTrue(connectedLatch.await(2, TimeUnit.SECONDS))
        val wakeLatencyMs = System.currentTimeMillis() - emitTimeMs
        assertTrue(wakeLatencyMs < 2_000L, "Expected immediate wake, took ${wakeLatencyMs}ms")
        assertTrue(healthStates.any { it is PullPointHealth.Connected })
        job.cancelAndJoin()
    }

    @Test
    fun `computes jittered exponential backoff bounded to 2s through 60s`() {
        val mediaPtz = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val subscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtz,
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            monotonicClock = monotonicClock,
            lanPolicy = testLoopbackLanPolicy,
            jitterMultiplierProvider = { 1.0 }
        )

        assertEquals(2_000L, subscriber.computeBackoffMs(1))
        assertEquals(4_000L, subscriber.computeBackoffMs(2))
        assertEquals(8_000L, subscriber.computeBackoffMs(3))
        assertEquals(16_000L, subscriber.computeBackoffMs(4))
        assertEquals(32_000L, subscriber.computeBackoffMs(5))
        assertEquals(60_000L, subscriber.computeBackoffMs(6))
        assertEquals(60_000L, subscriber.computeBackoffMs(10))
    }

    @Test
    fun `Unsubscribe is bounded to 1500ms timeout on cancel when server stalls`() = runBlocking {
        val connectedLatch = CountDownLatch(1)
        val unsubscribeCalled = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("CreatePullPointSubscription") ->
                        MockResponse().setBody(TestFixtures.load("tapo_pullpoint_create.xml"))
                    body.contains("PullMessages") -> {
                        MockResponse().setBody(TestFixtures.load("tapo_pullpoint_initialized.xml"))
                    }
                    body.contains("Unsubscribe") -> {
                        unsubscribeCalled.countDown()
                        MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val mediaPtz = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val subscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtz,
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            monotonicClock = monotonicClock,
            lanPolicy = testLoopbackLanPolicy
        )

        val healthStates = CopyOnWriteArrayList<PullPointHealth>()
        val job = launch(Dispatchers.Default) {
            subscriber.runLoop(
                camera = sampleCamera(),
                password = "pass",
                debounceSeconds = 10,
                onMotionDetected = {},
                onHealthChanged = {
                    healthStates.add(it)
                    if (it is PullPointHealth.Connected) {
                        connectedLatch.countDown()
                    }
                },
                wifiReconnectSignal = emptyFlow()
            )
        }

        assertTrue(connectedLatch.await(2, TimeUnit.SECONDS))
        delay(50L)
        val cancelStartMs = System.currentTimeMillis()
        job.cancelAndJoin()
        val cancelWallElapsed = System.currentTimeMillis() - cancelStartMs

        assertTrue(unsubscribeCalled.await(1, TimeUnit.SECONDS))
        assertTrue(cancelWallElapsed < 3_000L, "Unsubscribe stalled cancellation for ${cancelWallElapsed}ms")
        assertEquals(PullPointHealth.Paused, healthStates.last())
    }

    @Test
    fun `topic suffix matching and boolean parsing handle Tapo variants cleanly`() {
        val mediaPtz = OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            lanPolicy = testLoopbackLanPolicy
        )
        val subscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtz,
            baseHttpClient = baseHttpClient,
            pullParserProvider = kxmlPullParserProvider(),
            clockProvider = clock,
            monotonicClock = monotonicClock,
            lanPolicy = testLoopbackLanPolicy
        )

        assertTrue(subscriber.isMotionTopic("tns1:VideoAnalytics/MotionDetection"))
        assertTrue(subscriber.isMotionTopic("tns1:RuleEngine/CellMotionDetector/Motion"))
        assertTrue(subscriber.isMotionTopic("CellMotionDetector/Motion"))
        assertTrue(subscriber.isMotionTopic("tt:RuleEngine/MotionRegionDetector/Motion"))
        assertTrue(subscriber.isMotionTopic("tns1:VideoSource/MotionAlarm"))
        assertEquals(false, subscriber.isMotionTopic("tns1:Device/Trigger/DigitalInput"))
        assertEquals(false, subscriber.isMotionTopic(null))

        assertEquals(true, subscriber.parseOnvifBoolean("true"))
        assertEquals(true, subscriber.parseOnvifBoolean(" 1 "))
        assertEquals(false, subscriber.parseOnvifBoolean("FALSE"))
        assertEquals(false, subscriber.parseOnvifBoolean("0"))
        assertEquals(null, subscriber.parseOnvifBoolean("invalid"))
        assertEquals(null, subscriber.parseOnvifBoolean(null))
    }

    private fun sampleCamera() = CameraConfig(
        id = "cam-1",
        displayName = "Nursery",
        enabled = true,
        host = "127.0.0.1",
        onvifPort = server.port,
        username = "admin",
        hasStoredPassword = true,
        mainStreamUri = "rtsp://127.0.0.1:554/stream1",
        subStreamUri = "rtsp://127.0.0.1:554/stream2",
        onvifMotionSupported = true
    )
}

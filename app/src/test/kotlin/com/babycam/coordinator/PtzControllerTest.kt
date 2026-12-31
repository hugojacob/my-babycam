/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.coordinator

import androidx.test.core.app.ApplicationProvider
import com.babycam.BabyCamApplication
import com.babycam.TestAppContainer
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.onvif.OnvifMediaPtzClient
import com.babycam.di.AndroidXmlPullParserProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PtzControllerTest {

    private lateinit var app: BabyCamApplication
    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        mockWebServer = MockWebServer()
        mockWebServer.start()
    }

    @After
    fun tearDown() {
        runCatching { mockWebServer.shutdown() }
    }

    @Test
    fun deadzone_heartbeat_deadManStop_andTimeoutUnsupportedPersistence() = runBlocking {
        val soapOk = """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><tptz:ContinuousMoveResponse xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"/></s:Body></s:Envelope>"""
        val timeoutFault = """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><s:Fault><s:Code><s:Value>s:Sender</s:Value><s:Subcode><s:Value>ter:InvalidArgVal</s:Value></s:Subcode></s:Code><s:Reason><s:Text xml:lang="en">Timeout not supported</s:Text></s:Reason></s:Fault></s:Body></s:Envelope>"""
        val stopOk = """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><tptz:StopResponse xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"/></s:Body></s:Envelope>"""

        // 1st ContinuousMove triggers Timeout fault -> retries without Timeout -> succeeds -> heartbeat -> dead-man Stop
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody(timeoutFault))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(soapOk))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(soapOk))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(stopOk))

        val container = TestAppContainer(
            context = app,
            initialCameras = listOf(
                TestAppContainer.defaultNurseryCamera(
                    id = "cam_1",
                    host = "127.0.0.1",
                    onvifPort = mockWebServer.port,
                    ptzSupported = true
                )
            )
        )
        container.fakeCredentialVault.savePassword("cam_1", "secret")

        // Deadzone input (< 0.15f) sends zero ONVIF calls
        container.ptzController.onJoystickMove("cam_1", 0.05f, 0.05f)
        delay(40L)
        assertEquals(0, mockWebServer.requestCount)

        // Valid joystick deflection triggers ContinuousMove + Timeout fallback persistence
        container.ptzController.onJoystickMove("cam_1", 0.8f, 0.0f)
        awaitCondition(timeoutMs = 3_000L) {
            container.cameraRepository.getById("cam_1")?.ptzTimeoutSupported == false &&
                container.ptzController.ptzStatus.value["cam_1"]?.isMoving == true
        }
        assertFalse(container.cameraRepository.getById("cam_1")!!.ptzTimeoutSupported)
        assertTrue(container.ptzController.ptzStatus.value["cam_1"]?.isMoving == true)

        // Dead-man watchdog (250 ms in TestAppContainer) fires Stop automatically
        awaitCondition(timeoutMs = 3_000L) {
            container.ptzController.ptzStatus.value["cam_1"]?.isMoving != true &&
                mockWebServer.requestCount >= 3
        }
        assertFalse(container.ptzController.ptzStatus.value["cam_1"]?.isMoving == true)

        val bodies = buildList {
            repeat(mockWebServer.requestCount) {
                add(mockWebServer.takeRequest().body.readUtf8())
            }
        }
        assertTrue(bodies.any { it.contains("ContinuousMove") && !it.contains("<tptz:Timeout>") })
        assertTrue(bodies.any { it.contains("<tptz:Stop") })
    }

    @Test
    fun onWindowFocusLost_immediatelyStopsActiveMovement() = runBlocking {
        val soapOk = """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><tptz:ContinuousMoveResponse xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"/></s:Body></s:Envelope>"""
        val stopOk = """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body><tptz:StopResponse xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"/></s:Body></s:Envelope>"""
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(soapOk))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(stopOk))

        val container = TestAppContainer(
            context = app,
            initialCameras = listOf(
                TestAppContainer.defaultNurseryCamera(
                    id = "cam_1",
                    host = "127.0.0.1",
                    onvifPort = mockWebServer.port,
                    ptzSupported = true
                )
            )
        )
        container.fakeCredentialVault.savePassword("cam_1", "secret")

        container.ptzController.onJoystickMove("cam_1", -0.9f, 0.5f)
        awaitCondition(timeoutMs = 3_000L) {
            container.ptzController.ptzStatus.value["cam_1"]?.isMoving == true
        }
        assertTrue(container.ptzController.ptzStatus.value["cam_1"]?.isMoving == true)

        container.ptzController.onWindowFocusLost()
        awaitCondition(timeoutMs = 3_000L) {
            container.ptzController.ptzStatus.value["cam_1"]?.isMoving != true &&
                mockWebServer.requestCount >= 2
        }
        assertFalse(container.ptzController.ptzStatus.value["cam_1"]?.isMoving == true)

        val lastReq = buildList {
            repeat(mockWebServer.requestCount) {
                add(mockWebServer.takeRequest().body.readUtf8())
            }
        }.last()
        assertTrue(lastReq.contains("<tptz:Stop"))
    }

    private suspend fun awaitCondition(timeoutMs: Long, predicate: suspend () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            delay(20L)
        }
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}

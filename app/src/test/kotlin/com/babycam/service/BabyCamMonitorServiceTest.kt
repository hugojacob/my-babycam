/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.babycam.BabyCamApplication
import com.babycam.TestAppContainer
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BabyCamMonitorServiceTest {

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
    fun onCreate_createsSilentMonitorChannel_startsSpecialUseForeground_andHoldsWifiLock() = runBlocking {
        val container = TestAppContainer(
            context = app,
            initialCameras = listOf(
                TestAppContainer.defaultNurseryCamera(id = "cam_1", host = "127.0.0.1", onvifPort = mockWebServer.port)
            ),
            initialSchedules = listOf(
                TestAppContainer.defaultAllDaySchedule(
                    cameraId = "cam_1",
                    triggers = setOf(TriggerType.TAPO_BABY_CRY) // No ONVIF_MOTION -> no CPU wakelock!
                )
            )
        )
        app.overrideContainerForTesting(container)

        val controller = Robolectric.buildService(BabyCamMonitorService::class.java)
        val service = controller.create().startCommand(0, 1).get()
        delay(50L)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = nm.getNotificationChannel(BabyCamMonitorService.MONITOR_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel!!.importance)
        assertEquals(null, channel.sound)
        assertFalse(channel.shouldVibrate())
        assertFalse(channel.shouldShowLights())

        val shadowService = Shadows.shadowOf(service)
        assertEquals(BabyCamMonitorService.NOTIFICATION_ID_MONITOR, shadowService.lastForegroundNotificationId)
        assertTrue(shadowService.isLastForegroundNotificationAttached)
        assertNotNull(shadowService.lastForegroundNotification)
        val serviceInfo = app.packageManager.getServiceInfo(
            android.content.ComponentName(app, BabyCamMonitorService::class.java),
            android.content.pm.PackageManager.GET_META_DATA
        )
        assertFalse(serviceInfo.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, serviceInfo.foregroundServiceType)
        assertTrue(service.isHoldingWifiLock())
        // Tapo Cry-only monitoring must NOT hold a continuous CPU WakeLock
        assertFalse(service.isHoldingCpuWakeLock())

        controller.destroy()
        assertFalse(service.isHoldingWifiLock())
        container.close()
    }

    @Test
    fun cpuWakeLockAutoManagedForActivePullPoint_andStopsSelfWhenMonitoringDisabled(): Unit = runBlocking {
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody("Busy"))

        val container = TestAppContainer(
            context = app,
            initialCameras = listOf(
                TestAppContainer.defaultNurseryCamera(id = "cam_1", host = "127.0.0.1", onvifPort = mockWebServer.port)
            ),
            initialSchedules = listOf(
                TestAppContainer.defaultAllDaySchedule(
                    cameraId = "cam_1",
                    triggers = setOf(TriggerType.ONVIF_MOTION)
                )
            )
        )
        app.overrideContainerForTesting(container)

        val controller = Robolectric.buildService(BabyCamMonitorService::class.java)
        val service = controller.create().get()
        delay(80L)

        assertTrue("Expected PullPoint job active", "cam_1" in service.activePullPointCameraIds())
        assertTrue("Expected CPU wakelock held while PullPoint active", service.isHoldingCpuWakeLock())

        // Disabling monitoring stops service & releases CPU wakelock
        container.userPreferencesRepository.update { UserPreferences(monitoringEnabled = false) }
        delay(80L)

        assertFalse(service.isHoldingCpuWakeLock())
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
        controller.destroy()
        container.close()
    }

    @Test
    fun bootAndUpdateReceiver_startsForegroundServiceOnBootAndUpdate_andHandlesFgsException() {
        val receiver = BootAndUpdateReceiver()

        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        val startedOnBoot = Shadows.shadowOf(app).nextStartedService
        assertNotNull(startedOnBoot)
        assertEquals(BabyCamMonitorService::class.java.name, startedOnBoot.component?.className)

        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        val startedOnUpdate = Shadows.shadowOf(app).nextStartedService
        assertNotNull(startedOnUpdate)
        assertEquals(BabyCamMonitorService::class.java.name, startedOnUpdate.component?.className)

        // Ignored / removed actions (including QUICKBOOT_POWERON) do nothing
        receiver.onReceive(app, Intent("android.intent.action.QUICKBOOT_POWERON"))
        assertEquals(null, Shadows.shadowOf(app).nextStartedService)
        receiver.onReceive(app, Intent("com.example.UNKNOWN"))
        assertEquals(null, Shadows.shadowOf(app).nextStartedService)

        // ForegroundServiceStartNotAllowedException is safely caught
        val throwingContext = object : android.content.ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): android.content.ComponentName? {
                throw ForegroundServiceStartNotAllowedException("Simulated BAL FGS restriction")
            }
        }
        receiver.onReceive(throwingContext, Intent(Intent.ACTION_BOOT_COMPLETED))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}

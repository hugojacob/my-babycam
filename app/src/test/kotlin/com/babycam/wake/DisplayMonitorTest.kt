/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.wake

import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Looper
import android.view.Display
import androidx.test.core.app.ApplicationProvider
import com.babycam.BabyCamApplication
import com.babycam.TestAppContainer
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.model.UserPreferences
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DisplayMonitorTest {

    private lateinit var app: BabyCamApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun edgeTriggeredDefaultDisplayOnly_ignoresNonDefaultAndInitialWakeTransition() = runBlocking {
        var screenOffCount = 0
        var watchdogCount = 0
        val monitorScope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        val monitor = DisplayMonitor(
            context = app,
            applicationScope = monitorScope,
            onScreenOffDetected = { screenOffCount++ },
            onWakeWatchdogExpired = { watchdogCount++ },
            wakeWatchdogTimeoutMs = 50L
        )
        try {
            // Initial STATE_OFF -> STATE_ON must NOT trigger screen off
            monitor.handleDisplayStateTransition(Display.STATE_OFF)
            assertFalse(monitor.isDisplayOn.value)
            assertEquals(0, screenOffCount)

            monitor.handleDisplayStateTransition(Display.STATE_ON)
            assertTrue(monitor.isDisplayOn.value)
            assertEquals(0, screenOffCount)

            // STATE_ON -> STATE_OFF fires screenOffDetected
            monitor.handleDisplayStateTransition(Display.STATE_OFF)
            assertFalse(monitor.isDisplayOn.value)
            assertEquals(1, screenOffCount)

            // Repeated STATE_OFF -> STATE_DOZE does NOT re-fire
            monitor.handleDisplayStateTransition(Display.STATE_DOZE)
            assertEquals(1, screenOffCount)

            // Wake watchdog expires if STATE_ON never arrives
            val defaultDisplay = app.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)
            Shadows.shadowOf(defaultDisplay).setState(Display.STATE_OFF)
            monitor.startWakeWatchdog()
            delay(80L)
            assertEquals(1, watchdogCount)

            // Wake watchdog cancels if STATE_ON arrives before timeout
            Shadows.shadowOf(defaultDisplay).setState(Display.STATE_OFF)
            monitor.startWakeWatchdog()
            Shadows.shadowOf(defaultDisplay).setState(Display.STATE_ON)
            monitor.handleDisplayStateTransition(Display.STATE_ON)
            delay(80L)
            assertEquals(1, watchdogCount)
        } finally {
            monitor.stop()
            monitorScope.cancel()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun displayMonitorInApplicationScope_tearsDownEvenWhenMonitoringDisabledAndServiceStopped() = runBlocking {
        val container = TestAppContainer(
            context = app,
            initialPrefs = UserPreferences(monitoringEnabled = false)
        )
        app.overrideContainerForTesting(container)
        container.displayMonitor.start()

        container.isActivityStartedFlag = true
        container.displayMonitor.handleDisplayStateTransition(Display.STATE_ON)

        val finished = mutableListOf<Long>()
        container.alertCoordinator.registerFinishActivityCallback(77L) { finished.add(77L) }
        container.alertCoordinator.dispatch(WakeAlertAction.RegisterActivitySession(77L))
        container.alertCoordinator.onActivityVisibleChanged(true)
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(
                cameraId = "cam_1",
                enabledCameraIds = listOf("cam_1")
            )
        )
        delay(60L)

        assertTrue(container.fakeStreamPlayerFactory.playersByCamera.containsKey("cam_1"))

        // Send ACTION_SCREEN_OFF while monitoringEnabled == false and BabyCamMonitorService stopped
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(80L)

        assertEquals(
            MonitorLifecycleState.IDLE_SCREEN_OFF,
            container.alertCoordinator.state.value.lifecycleState
        )
        assertEquals(
            1,
            container.fakeStreamPlayerFactory.playersByCamera.getValue("cam_1").stopAndReleaseCount
        )
        assertEquals(listOf(77L), finished)

        container.close()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}

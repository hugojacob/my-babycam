/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.e2e

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.babycam.BabyCamApplication
import com.babycam.MonitorActivity
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.TriggerType
import java.io.ByteArrayOutputStream
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Isolated UI Automator ([UiDevice]) end-to-end journey test verifying `MonitorActivity` launch,
 * Live Monitoring <-> Settings Guard navigation, and system/UI back handling without a competing
 * `createComposeRule()` host Activity.
 */
@RunWith(AndroidJUnit4::class)
class BabyCamUiDeviceE2eTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun uiDevice_monitorActivityLaunchNavigationAndBackHandling() {
        runBlocking { seedSingleCamera() }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        runCatching { device.executeShellCommand("wm dismiss-keyguard") }

        val launchIntent = Intent(context, MonitorActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        context.startActivity(launchIntent)

        assertTrue(
            "Expected com.babycam window to appear",
            device.wait(Until.hasObject(By.pkg("com.babycam")), 10_000L)
        )

        val appContainer = (context.applicationContext as BabyCamApplication).container

        // If SetupChecklist opened (standalone run without pre-granted OS permissions),
        // verify SETTINGS_GUARD then navigate Back to Live Monitor.
        val setupTitle = device.wait(Until.findObject(By.text("Setup Checklist")), 3_000L)
        if (setupTitle != null) {
            assertEquals(
                MonitorLifecycleState.SETTINGS_GUARD,
                appContainer.alertCoordinator.state.value.lifecycleState
            )
            val topBarBack = device.wait(Until.findObject(By.desc("Back")), 2_000L)
            if (topBarBack != null) {
                topBarBack.click()
            } else {
                device.pressBack()
            }
            device.waitForIdle(2_000L)
        }

        // Live monitoring root active -> navigate into Global Settings (SETTINGS_GUARD) -> Cameras -> Back -> Back
        val settingsButton = device.wait(Until.findObject(By.desc("Settings")), 8_000L)
        if (settingsButton == null) {
            val dumpOut = ByteArrayOutputStream()
            runCatching { device.dumpWindowHierarchy(dumpOut) }
            throw AssertionError(
                "Expected Settings button on Live Monitor screen. Window hierarchy:\n" +
                    dumpOut.toString(Charsets.UTF_8.name()).take(3000)
            )
        }
        assertEquals(
            MonitorLifecycleState.MANUAL_VIEWING,
            appContainer.alertCoordinator.state.value.lifecycleState
        )
        settingsButton.click()

        assertNotNull(
            "Expected Editing guard badge in Settings",
            device.wait(Until.findObject(By.text("Editing")), 5_000L)
        )
        assertEquals(
            MonitorLifecycleState.SETTINGS_GUARD,
            appContainer.alertCoordinator.state.value.lifecycleState
        )

        val camerasRow = device.wait(Until.findObject(By.text("Cameras")), 5_000L)
        assertNotNull("Expected Cameras row in GlobalSettings", camerasRow)
        camerasRow!!.click()
        assertNotNull(
            "Expected Nursery camera in CameraListScreen",
            device.wait(Until.findObject(By.text("Nursery")), 5_000L)
        )

        device.pressBack()
        assertNotNull(
            "Expected return to GlobalSettings",
            device.wait(Until.findObject(By.text("Cameras")), 5_000L)
        )

        device.pressBack()
        assertNotNull(
            "Expected return to Live Monitor after Back from Settings",
            device.wait(Until.findObject(By.desc("Settings")), 5_000L)
        )
        assertEquals(
            MonitorLifecycleState.MANUAL_VIEWING,
            appContainer.alertCoordinator.state.value.lifecycleState
        )

        device.pressHome()
        device.waitForIdle(2_000L)
    }

    private suspend fun seedSingleCamera() {
        val app = context.applicationContext as? BabyCamApplication ?: return
        val container = app.container
        val existingIds = container.cameraRepository.getAll().map { it.id }
        for (oldId in existingIds) {
            if (oldId != "cam-e2e-1") {
                container.cameraRepository.delete(oldId)
            }
        }
        val cam1 = CameraConfig(
            id = "cam-e2e-1",
            displayName = "Nursery",
            enabled = true,
            host = "10.0.2.2",
            onvifPort = 8088,
            username = "babycam",
            hasStoredPassword = true,
            mainStreamUri = "rtsp://10.0.2.2:8554/cam1_hd",
            subStreamUri = "rtsp://10.0.2.2:8554/cam1_sd",
            mainProfileToken = "profile_hd",
            subProfileToken = "profile_sd",
            ptzSupported = true,
            ptzProfileToken = "profile_hd",
            ptzTimeoutSupported = true,
            onvifMotionSupported = true,
            tapoCameraName = "Nursery",
            sortOrder = 0
        )
        val sched1 = CameraSchedule(
            id = "sched-e2e-1",
            cameraId = cam1.id,
            name = "E2E All-Day Nursery",
            enabled = true,
            activeDays = DayOfWeek.entries.toSet(),
            startTime = LocalTime.of(0, 0),
            endTime = LocalTime.of(0, 0),
            isAllDay = true,
            triggers = setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION)
        )
        container.cameraRepository.upsert(cam1, "secret123")
        container.scheduleRepository.upsert(sched1)
        container.userPreferencesRepository.update {
            it.copy(
                monitoringEnabled = true,
                tapoPackageName = "com.tplink.iot",
                triggerDebounceSeconds = 2
            )
        }
    }
}

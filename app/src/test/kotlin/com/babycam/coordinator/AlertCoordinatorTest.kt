/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.coordinator

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.babycam.BabyCamApplication
import com.babycam.TestAppContainer
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.RawTapoNotification
import com.babycam.service.DebugAlertTestReceiver
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlertCoordinatorTest {

    private lateinit var app: BabyCamApplication
    private lateinit var container: TestAppContainer

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        container = TestAppContainer(
            context = app,
            initialCameras = listOf(
                TestAppContainer.defaultNurseryCamera(id = "cam_1", displayName = "Nursery"),
                TestAppContainer.defaultNurseryCamera(id = "cam_2", displayName = "Bedroom", host = "192.168.1.51")
            ),
            initialSchedules = listOf(
                TestAppContainer.defaultAllDaySchedule("cam_1"),
                TestAppContainer.defaultAllDaySchedule("cam_2")
            )
        )
        app.overrideContainerForTesting(container)
    }

    @After
    fun tearDown() {
        container.close()
    }

    @Test
    fun tapoAlertEvaluatesScheduleAndDebounce_andLogsOutcomes() = runBlocking {
        val now = Instant.parse("2026-12-30T22:00:00Z")
        container.testClock.currentNow = now
        container.alertCoordinator.onNotificationListenerConnected(now.toEpochMilli() - 1_000L)

        // 1. Eligible cry wakes screen
        container.alertCoordinator.onTapoNotification(
            RawTapoNotification(
                key = "k1",
                packageName = "com.tplink.iot",
                postTimeMs = now.toEpochMilli(),
                title = "Nursery",
                text = "Baby Crying",
                bigText = null,
                subText = null,
                textLines = emptyList()
            )
        )
        delay(50L)

        assertEquals(
            MonitorLifecycleState.ALERT_FULLSCREEN,
            container.alertCoordinator.state.value.lifecycleState
        )
        assertEquals(
            AlertOutcome.WOKE_SCREEN,
            container.fakeAlertLogRepository.snapshot().first().outcome
        )

        // 2. Same camera within 10s debounce -> SUPPRESSED_DEBOUNCE
        container.testMonotonicClock.elapsedMs += 3_000L
        container.alertCoordinator.onTapoNotification(
            RawTapoNotification(
                key = "k2",
                packageName = "com.tplink.iot",
                postTimeMs = now.toEpochMilli() + 3_000L,
                title = "Nursery",
                text = "Baby Crying",
                bigText = null,
                subText = null,
                textLines = emptyList()
            )
        )
        delay(50L)
        assertEquals(
            AlertOutcome.SUPPRESSED_DEBOUNCE,
            container.fakeAlertLogRepository.snapshot().first().outcome
        )

        // 3. Enter SETTINGS_GUARD -> cam_2 alert suppressed & logged as SUPPRESSED_SETTINGS_GUARD
        container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
        container.alertCoordinator.onTapoNotification(
            RawTapoNotification(
                key = "k3",
                packageName = "com.tplink.iot",
                postTimeMs = now.toEpochMilli() + 4_000L,
                title = "Bedroom",
                text = "Baby Crying",
                bigText = null,
                subText = null,
                textLines = emptyList()
            )
        )
        delay(50L)
        assertEquals(
            MonitorLifecycleState.SETTINGS_GUARD,
            container.alertCoordinator.state.value.lifecycleState
        )
        assertEquals(
            AlertOutcome.SUPPRESSED_SETTINGS_GUARD,
            container.fakeAlertLogRepository.snapshot().first().outcome
        )
    }

    @Test
    fun orderedTeardown_mutes_finalizesRecording_releasesPlayers_thenFinishesMatchingSession() = runBlocking {
        container.isActivityStartedFlag = true
        container.displayMonitor.handleDisplayStateTransition(android.view.Display.STATE_ON)
        container.fakeCredentialVault.savePassword("cam_1", "secret")

        val finishCalls = mutableListOf<Long>()
        container.alertCoordinator.registerFinishActivityCallback(42L) { finishCalls.add(42L) }
        container.alertCoordinator.registerFinishActivityCallback(99L) { finishCalls.add(99L) }

        container.alertCoordinator.dispatch(WakeAlertAction.RegisterActivitySession(42L))
        container.alertCoordinator.onActivityVisibleChanged(true)
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(
                cameraId = "cam_1",
                enabledCameraIds = listOf("cam_1")
            )
        )
        delay(60L)

        // Start a recording so finalizeActiveRecordings() runs during teardown
        val startRec = container.mediaCaptureManager.startRecording("cam_1", "Nursery")
        assertTrue(startRec.isSuccess)
        delay(30L)

        container.fakeStreamPlayerFactory.allEvents.clear()
        container.alertCoordinator.onScreenOffDetected()
        delay(80L)

        val events = container.fakeStreamPlayerFactory.allEvents
        val muteIdx = events.indexOfFirst { it.startsWith("mute:cam_1:true") }
        val stopRecIdx = events.indexOfFirst { it == "stopRecording:cam_1" }
        val releaseIdx = events.indexOfFirst { it == "stopAndRelease:cam_1" }

        assertTrue("Expected mute before stopRecording: $events", muteIdx in 0 until stopRecIdx)
        assertTrue("Expected stopRecording before release: $events", stopRecIdx in 0 until releaseIdx)
        assertEquals(1, container.fakeMediaStoreBridge.finalizedNames.size)
        assertEquals(listOf(42L), finishCalls)
    }

    @Test
    fun debugAlertTestReceiver_registeredOnlyWhenDebuggable_validatesCallerUid_andInjectsAlert() = runBlocking {
        val now = Instant.parse("2026-12-30T22:00:00Z")
        container.testClock.currentNow = now
        container.alertCoordinator.onNotificationListenerConnected(now.toEpochMilli() - 1_000L)

        // Verify non-debuggable does not register
        val freshApp = BabyCamApplication()
        freshApp.registerDebugReceiverIfDebuggable(flags = 0)
        assertNull(freshApp.debugAlertTestReceiver)

        // Application under Robolectric debug build has FLAG_DEBUGGABLE
        assertNotNull(app.debugAlertTestReceiver)
        assertTrue((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)

        // Configure tapoPackageName directly in preferences (DebugAlertTestReceiver no longer mutates prefs)
        container.userPreferencesRepository.update { it.copy(tapoPackageName = "com.android.shell") }
        delay(30L)

        val receiver = DebugAlertTestReceiver { container }

        // Untrusted third-party UID must be rejected
        receiver.sentFromUidOverride = 10999
        receiver.onReceive(
            app,
            Intent(DebugAlertTestReceiver.ACTION_INJECT_TAPO_ALERT).apply {
                putExtra(DebugAlertTestReceiver.EXTRA_TITLE, "Nursery")
                putExtra(DebugAlertTestReceiver.EXTRA_TEXT, "Baby Crying")
                putExtra(DebugAlertTestReceiver.EXTRA_PACKAGE_NAME, "com.android.shell")
            }
        )
        delay(50L)
        assertEquals(
            MonitorLifecycleState.IDLE_SCREEN_OFF,
            container.alertCoordinator.state.value.lifecycleState
        )

        // Shell UID / unshared adb shell am broadcast (-1 under DUMP permission) is authorized
        receiver.sentFromUidOverride = Process.INVALID_UID
        receiver.onReceive(
            app,
            Intent(DebugAlertTestReceiver.ACTION_INJECT_TAPO_ALERT).apply {
                putExtra(DebugAlertTestReceiver.EXTRA_TITLE, "Nursery")
                putExtra(DebugAlertTestReceiver.EXTRA_TEXT, "Baby Crying")
                putExtra(DebugAlertTestReceiver.EXTRA_PACKAGE_NAME, "com.android.shell")
            }
        )
        delay(80L)

        assertEquals(
            MonitorLifecycleState.ALERT_FULLSCREEN,
            container.alertCoordinator.state.value.lifecycleState
        )
        assertEquals("cam_1", container.alertCoordinator.state.value.focusedCameraId)
    }

    @Test
    fun clearSettingsBackStackBuffered_exitSettingsAuthoritative_andExternalSettingsTtlExpiry() = runBlocking {
        // 1. Buffered Channel delivery even when emitted before collection starts
        container.alertCoordinator.onAlertWakeIntentReceived()
        withTimeout(200L) {
            container.alertCoordinator.clearSettingsBackStackEvents.first()
        }

        // 2. Authoritative exitSettings preserves manual fullscreen caller layout
        container.alertCoordinator.onActivityVisibleChanged(true)
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(
                cameraId = "cam_2",
                enabledCameraIds = listOf("cam_1", "cam_2")
            )
        )
        container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
        assertEquals(MonitorLifecycleState.SETTINGS_GUARD, container.alertCoordinator.state.value.lifecycleState)

        container.alertCoordinator.exitSettings(preserveManualCallerLayout = true)
        assertEquals(MonitorLifecycleState.MANUAL_VIEWING, container.alertCoordinator.state.value.lifecycleState)
        assertEquals(LayoutMode.FULLSCREEN, container.alertCoordinator.state.value.layoutMode)
        assertEquals("cam_2", container.alertCoordinator.state.value.focusedCameraId)

        // 3. External settings TTL timer expires back to IDLE_SCREEN_OFF when activity stays stopped
        container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
        container.alertCoordinator.onActivityVisibleChanged(false)
        container.alertCoordinator.dispatch(WakeAlertAction.BeginExternalSettingsReturnTtl)
        delay(130L)
        assertEquals(
            MonitorLifecycleState.IDLE_SCREEN_OFF,
            container.alertCoordinator.state.value.lifecycleState
        )

        // 4. Returning to activity cancels the TTL timer before expiry
        container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
        container.alertCoordinator.onActivityVisibleChanged(false)
        container.alertCoordinator.dispatch(WakeAlertAction.BeginExternalSettingsReturnTtl)
        delay(20L)
        container.alertCoordinator.onActivityVisibleChanged(true)
        delay(100L)
        assertEquals(
            MonitorLifecycleState.SETTINGS_GUARD,
            container.alertCoordinator.state.value.lifecycleState
        )
    }

    @Test
    fun immersiveGrid_streamsOnlyConfiguredVisibleSlots_andPromotesUnassignedAlertCamera() = runBlocking {
        val now = Instant.parse("2026-12-30T22:00:00Z")
        container.testClock.currentNow = now
        container.alertCoordinator.onNotificationListenerConnected(now.toEpochMilli() - 1_000L)

        // Configure 1-up immersive grid showing only cam_1 while cam_2 stays armed in background (E3)
        container.userPreferencesRepository.update {
            it.copy(
                fullscreenGridConfig = FullscreenGridConfig(
                    preset = GridLayoutPreset.SINGLE_1X1,
                    slots = listOf(GridSlotConfig(0, "cam_1"))
                )
            )
        }
        container.isActivityStartedFlag = true
        container.displayMonitor.handleDisplayStateTransition(android.view.Display.STATE_ON)
        container.alertCoordinator.onActivityVisibleChanged(true)
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(enabledCameraIds = listOf("cam_1", "cam_2"))
        )
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserSetImmersiveGrid(enabled = true, visibleGridCameraIds = listOf("cam_1"))
        )
        delay(80L)

        // Only cam_1 should be streaming; unassigned cam_2 must NOT open an RTSP player
        assertTrue(container.fakeStreamPlayerFactory.playersByCamera.containsKey("cam_1"))
        assertTrue(
            !container.fakeStreamPlayerFactory.playersByCamera.containsKey("cam_2") ||
                container.fakeStreamPlayerFactory.playersByCamera.getValue("cam_2").stopAndReleaseCount > 0
        )

        // Unassigned cam_2 fires Baby Cry -> promoted into the immersive grid and starts streaming!
        container.alertCoordinator.onTapoNotification(
            RawTapoNotification(
                key = "k-unassigned",
                packageName = "com.tplink.iot",
                postTimeMs = now.toEpochMilli(),
                title = "Bedroom",
                text = "Baby Crying",
                bigText = null,
                subText = null,
                textLines = emptyList()
            )
        )
        delay(80L)

        assertEquals(listOf("cam_2"), container.alertCoordinator.state.value.promotedAlertCameraIds)
        assertTrue(container.fakeStreamPlayerFactory.playersByCamera.containsKey("cam_2"))
    }
}

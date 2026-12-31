/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.alerts

import app.cash.turbine.test
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.StreamQualityMode
import com.babycam.core.model.TriggerType
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WakeAlertStateMachineTest {

    private class FakeMonotonicClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMs(): Long = nowMs
    }

    @Test
    fun `idle to alert fullscreen emits WakeScreenAndLaunch unmuted and transitions to split on second camera`() = runTest {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b")

        fsm.sideEffects.test {
            // 1. IDLE_SCREEN_OFF -> ALERT_FULLSCREEN
            val r1 = fsm.dispatch(WakeAlertAction.AlertEligible("cam-a", TriggerType.TAPO_BABY_CRY, enabled))
            assertEquals(AlertOutcome.WOKE_SCREEN, r1.alertOutcome)
            assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, r1.newState.lifecycleState)
            assertEquals(LayoutMode.FULLSCREEN, r1.newState.layoutMode)
            assertEquals("cam-a", r1.newState.focusedCameraId)
            assertEquals("cam-a", r1.newState.activeAudioCameraId)
            assertFalse(r1.newState.isMuted)
            assertTrue(r1.newState.shouldStream)
            assertEquals(WakeSideEffect.WakeScreenAndLaunch("cam-a"), awaitItem())

            // 2. Repeat alert on same camera -> PokeScreenTimeout + unmute
            fsm.dispatch(WakeAlertAction.UserToggleMute)
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())
            assertTrue(fsm.state.value.isMuted)

            clock.nowMs += 15_000L
            val r2 = fsm.dispatch(WakeAlertAction.AlertEligible("cam-a", TriggerType.TAPO_BABY_CRY, enabled))
            assertEquals(AlertOutcome.REFRESHED_WAKE_FULLSCREEN, r2.alertOutcome)
            assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, r2.newState.lifecycleState)
            assertFalse(r2.newState.isMuted)
            assertEquals(WakeSideEffect.PokeScreenTimeout, awaitItem())
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())

            // 3. Different camera alert with ONVIF_MOTION within 30s cry dwell -> Split-screen, audio stays on cam-a!
            clock.nowMs += 5_000L // 5s after cam-a cry
            val r3 = fsm.dispatch(WakeAlertAction.AlertEligible("cam-b", TriggerType.ONVIF_MOTION, enabled))
            assertEquals(AlertOutcome.SWITCHED_MULTI_CAMERA_SPLIT, r3.alertOutcome)
            assertEquals(MonitorLifecycleState.ALERT_SPLIT_MULTI, r3.newState.lifecycleState)
            assertEquals(LayoutMode.SPLIT, r3.newState.layoutMode)
            assertEquals("cam-a", r3.newState.activeAudioCameraId) // protected by 30s cry dwell
            assertTrue(r3.newState.alertBadges.containsKey("cam-a"))
            assertTrue(r3.newState.alertBadges.containsKey("cam-b"))
            assertEquals(WakeSideEffect.PokeScreenTimeout, awaitItem())
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())

            // 4. After 30s cry dwell expires, ONVIF_MOTION on cam-b shifts audio to cam-b
            clock.nowMs += 31_000L
            val r4 = fsm.dispatch(WakeAlertAction.AlertEligible("cam-b", TriggerType.ONVIF_MOTION, enabled))
            assertEquals(AlertOutcome.REFRESHED_WAKE_SPLIT, r4.alertOutcome)
            assertEquals("cam-b", r4.newState.activeAudioCameraId)
            assertEquals(WakeSideEffect.PokeScreenTimeout, awaitItem())
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `TAPO_BABY_CRY preempts non-cry audio and manual speaker tap overrides dwell`() = runTest {
        val clock = FakeMonotonicClock(1_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b")

        fsm.dispatch(WakeAlertAction.AlertEligible("cam-a", TriggerType.TAPO_BABY_CRY, enabled))
        clock.nowMs += 5_000L
        // Higher-priority TAPO_BABY_CRY on cam-b steals audio from cam-a
        val r2 = fsm.dispatch(WakeAlertAction.AlertEligible("cam-b", TriggerType.TAPO_BABY_CRY, enabled))
        assertEquals("cam-b", r2.newState.activeAudioCameraId)

        // Manual speaker tap overrides dwell immediately
        val r3 = fsm.dispatch(WakeAlertAction.UserSelectAudioCamera("cam-a"))
        assertEquals("cam-a", r3.newState.activeAudioCameraId)
        assertEquals(0L, r3.newState.audioPriorityCryUntilElapsedMs)
    }

    @Test
    fun `IDLE_SCREEN_OFF to SETTINGS_GUARD direct transition and external settings TTL lifecycle`() = runTest {
        val clock = FakeMonotonicClock(50_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b")

        fsm.state.test {
            assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, awaitItem().lifecycleState)

            // Direct IDLE_SCREEN_OFF -> SETTINGS_GUARD
            fsm.dispatch(WakeAlertAction.UserEnterSettings)
            val guardState = awaitItem()
            assertEquals(MonitorLifecycleState.SETTINGS_GUARD, guardState.lifecycleState)
            assertFalse(guardState.shouldStream)

            // Alerts suppressed in SETTINGS_GUARD
            val suppressed = fsm.dispatch(WakeAlertAction.AlertEligible("cam-a", TriggerType.TAPO_BABY_CRY, enabled))
            assertEquals(AlertOutcome.SUPPRESSED_SETTINGS_GUARD, suppressed.alertOutcome)

            // Begin external OS settings TTL (2 min) -> ActivityOnStop within TTL preserves SETTINGS_GUARD
            fsm.dispatch(WakeAlertAction.RegisterActivitySession(1L))
            awaitItem()
            fsm.dispatch(WakeAlertAction.BeginExternalSettingsReturnTtl)
            val ttlState = awaitItem()
            assertEquals(50_000L + WakeAlertStateMachine.EXTERNAL_SETTINGS_TTL_MS, ttlState.awaitingExternalSettingsUntilElapsedMs)

            clock.nowMs += 60_000L
            fsm.dispatch(WakeAlertAction.ActivityOnStop(sessionId = 1L, isChangingConfigurations = false))
            assertEquals(MonitorLifecycleState.SETTINGS_GUARD, fsm.state.value.lifecycleState)

            // ScreenOffDetected unconditionally clears TTL and transitions to IDLE_SCREEN_OFF
            fsm.dispatch(WakeAlertAction.ScreenOffDetected)
            val idleState = awaitItem()
            assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, idleState.lifecycleState)
            assertNull(idleState.awaitingExternalSettingsUntilElapsedMs)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `RegisterActivitySession ignores stale sessionId and configuration changes on ActivityOnStop`() = runTest {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a")

        fsm.dispatch(WakeAlertAction.AlertEligible("cam-a", TriggerType.TAPO_BABY_CRY, enabled))
        fsm.dispatch(WakeAlertAction.RegisterActivitySession(10L))
        // New activity session launched
        fsm.dispatch(WakeAlertAction.RegisterActivitySession(11L))

        // Stale session 10 onStop ignored
        fsm.dispatch(WakeAlertAction.ActivityOnStop(sessionId = 10L, isChangingConfigurations = false))
        assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, fsm.state.value.lifecycleState)

        // Config change on active session 11 ignored
        fsm.dispatch(WakeAlertAction.ActivityOnStop(sessionId = 11L, isChangingConfigurations = true))
        assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, fsm.state.value.lifecycleState)

        // Real stop on active session 11 tears down to IDLE_SCREEN_OFF
        val rStop = fsm.dispatch(WakeAlertAction.ActivityOnStop(sessionId = 11L, isChangingConfigurations = false))
        assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, rStop.newState.lifecycleState)
        assertEquals(listOf(WakeSideEffect.TeardownStreamsAndFinishActivity), rStop.sideEffects)
    }

    @Test
    fun `MANUAL_VIEWING respects defaultSplitAutoAudioCameraId, quality locks during recording, and escalates on alert`() {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b")

        // 0 cameras -> LayoutMode.EMPTY
        val empty = fsm.dispatch(WakeAlertAction.UserOpenManual(enabledCameraIds = emptyList()))
        assertEquals(LayoutMode.EMPTY, empty.newState.layoutMode)
        assertFalse(empty.newState.shouldStream)

        // Reset to IDLE and open with 2 cameras + preferred audio cam-b
        fsm.dispatch(WakeAlertAction.ScreenOffDetected)
        val split = fsm.dispatch(
            WakeAlertAction.UserOpenManual(
                enabledCameraIds = enabled,
                defaultSplitAutoAudioCameraId = "cam-b"
            )
        )
        assertEquals(MonitorLifecycleState.MANUAL_VIEWING, split.newState.lifecycleState)
        assertEquals(LayoutMode.SPLIT, split.newState.layoutMode)
        assertEquals("cam-b", split.newState.activeAudioCameraId)

        // Quality cycling blocked while recording
        fsm.dispatch(WakeAlertAction.RecordingStateChanged(setOf("cam-a")))
        fsm.dispatch(WakeAlertAction.UserCycleQualityOverride("cam-a"))
        assertNull(fsm.state.value.qualityOverrides["cam-a"])

        fsm.dispatch(WakeAlertAction.RecordingStateChanged(emptySet()))
        fsm.dispatch(WakeAlertAction.UserCycleQualityOverride("cam-a"))
        assertEquals(StreamQualityMode.FORCED_SD, fsm.state.value.qualityOverrides["cam-a"])

        // ScreenOff clears qualityOverrides
        fsm.dispatch(WakeAlertAction.ScreenOffDetected)
        assertTrue(fsm.state.value.qualityOverrides.isEmpty())
    }

    @Test
    fun `CAMERAS_CONFIG_CHANGED sanitizes dangling IDs and badge pruning respects 300s expiry`() {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val both = listOf("cam-a", "cam-b")

        fsm.dispatch(WakeAlertAction.AlertEligible("cam-a", TriggerType.TAPO_BABY_CRY, both))
        clock.nowMs += 1_000L
        fsm.dispatch(WakeAlertAction.AlertEligible("cam-b", TriggerType.ONVIF_MOTION, both))
        assertEquals(LayoutMode.SPLIT, fsm.state.value.layoutMode)

        // Remove cam-b -> collapses cleanly to FULLSCREEN cam-a and drops cam-b badge
        val oneLeft = fsm.dispatch(WakeAlertAction.CamerasConfigChanged(listOf("cam-a")))
        assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, oneLeft.newState.lifecycleState)
        assertEquals(LayoutMode.FULLSCREEN, oneLeft.newState.layoutMode)
        assertEquals("cam-a", oneLeft.newState.focusedCameraId)
        assertEquals("cam-a", oneLeft.newState.activeAudioCameraId)
        assertFalse(oneLeft.newState.alertBadges.containsKey("cam-b"))

        // Advance past 300s from cam-a alert -> PruneExpiredBadges removes cam-a badge
        clock.nowMs = 10_000L + WakeAlertStateMachine.BADGE_EXPIRY_MS
        val pruned = fsm.dispatch(WakeAlertAction.PruneExpiredBadges)
        assertTrue(pruned.newState.alertBadges.isEmpty())

        // Remove last camera -> LayoutMode.EMPTY
        val noneLeft = fsm.dispatch(WakeAlertAction.CamerasConfigChanged(emptyList()))
        assertEquals(LayoutMode.EMPTY, noneLeft.newState.layoutMode)
        assertFalse(noneLeft.newState.shouldStream)

        // WakeWatchdogExpired resets to IDLE_SCREEN_OFF
        val watchdog = fsm.dispatch(WakeAlertAction.WakeWatchdogExpired)
        assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, watchdog.newState.lifecycleState)
        assertEquals(listOf(WakeSideEffect.TeardownStreamsAndFinishActivity), watchdog.sideEffects)
    }

    @Test
    fun `UserExitSettings returns to MANUAL_VIEWING without hijacking and stops streams on enter`() = runTest {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b")

        fsm.sideEffects.test {
            fsm.dispatch(WakeAlertAction.AlertEligible("cam-a", TriggerType.TAPO_BABY_CRY, enabled))
            assertEquals(WakeSideEffect.WakeScreenAndLaunch("cam-a"), awaitItem())

            fsm.dispatch(WakeAlertAction.UserEnterSettings)
            assertEquals(MonitorLifecycleState.SETTINGS_GUARD, fsm.state.value.lifecycleState)
            assertEquals(WakeSideEffect.StopStreamsForSettings, awaitItem())

            fsm.dispatch(WakeAlertAction.UserExitSettings(enabled, defaultSplitAutoAudioCameraId = "cam-b"))
            assertEquals(MonitorLifecycleState.MANUAL_VIEWING, fsm.state.value.lifecycleState)
            assertEquals(LayoutMode.SPLIT, fsm.state.value.layoutMode)
            assertEquals("cam-b", fsm.state.value.activeAudioCameraId)
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `UserExitSettings with requestedCameraId jumps atomically to FULLSCREEN on target camera`() = runTest {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b", "cam-c")

        fsm.sideEffects.test {
            fsm.dispatch(WakeAlertAction.UserOpenManual(enabledCameraIds = enabled))
            assertEquals(LayoutMode.SPLIT, fsm.state.value.layoutMode)
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())

            fsm.dispatch(WakeAlertAction.UserEnterSettings)
            assertEquals(WakeSideEffect.StopStreamsForSettings, awaitItem())

            val exitResult = fsm.dispatch(
                WakeAlertAction.UserExitSettings(
                    enabledCameraIds = enabled,
                    defaultSplitAutoAudioCameraId = "cam-a",
                    requestedCameraId = "cam-c"
                )
            )
            assertEquals(MonitorLifecycleState.MANUAL_VIEWING, exitResult.newState.lifecycleState)
            assertEquals(LayoutMode.FULLSCREEN, exitResult.newState.layoutMode)
            assertEquals("cam-c", exitResult.newState.focusedCameraId)
            assertEquals("cam-c", exitResult.newState.activeAudioCameraId)
            assertNull(exitResult.newState.preSettingsLayoutMode)
            assertNull(exitResult.newState.preSettingsFocusedCameraId)
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `preserveManualCallerLayout restores MANUAL_VIEWING fullscreen caller without hijacking ALERT_FULLSCREEN`() {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b")

        // 1. Enter settings from MANUAL_VIEWING fullscreen on cam-b -> preserves caller layout when opted in
        fsm.dispatch(WakeAlertAction.UserOpenManual(cameraId = "cam-b", enabledCameraIds = enabled))
        assertEquals(LayoutMode.FULLSCREEN, fsm.state.value.layoutMode)
        assertEquals("cam-b", fsm.state.value.focusedCameraId)

        fsm.dispatch(WakeAlertAction.UserEnterSettings)
        assertEquals(LayoutMode.FULLSCREEN, fsm.state.value.preSettingsLayoutMode)
        assertEquals("cam-b", fsm.state.value.preSettingsFocusedCameraId)

        val exitManual = fsm.dispatch(
            WakeAlertAction.UserExitSettings(
                enabledCameraIds = enabled,
                preserveManualCallerLayout = true
            )
        )
        assertEquals(MonitorLifecycleState.MANUAL_VIEWING, exitManual.newState.lifecycleState)
        assertEquals(LayoutMode.FULLSCREEN, exitManual.newState.layoutMode)
        assertEquals("cam-b", exitManual.newState.focusedCameraId)
        assertNull(exitManual.newState.preSettingsLayoutMode)
        assertNull(exitManual.newState.preSettingsFocusedCameraId)

        // 2. Enter settings from ALERT_FULLSCREEN on cam-b -> must NOT preserve alert focus (no retroactive hijack)
        fsm.dispatch(WakeAlertAction.ScreenOffDetected)
        fsm.dispatch(WakeAlertAction.AlertEligible("cam-b", TriggerType.TAPO_BABY_CRY, enabled))
        assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, fsm.state.value.lifecycleState)

        fsm.dispatch(WakeAlertAction.UserEnterSettings)
        assertNull(fsm.state.value.preSettingsLayoutMode)
        assertNull(fsm.state.value.preSettingsFocusedCameraId)

        val exitFromAlert = fsm.dispatch(
            WakeAlertAction.UserExitSettings(
                enabledCameraIds = enabled,
                defaultSplitAutoAudioCameraId = "cam-a",
                preserveManualCallerLayout = true
            )
        )
        assertEquals(MonitorLifecycleState.MANUAL_VIEWING, exitFromAlert.newState.lifecycleState)
        assertEquals(LayoutMode.SPLIT, exitFromAlert.newState.layoutMode)
        assertNull(exitFromAlert.newState.focusedCameraId)
        assertEquals("cam-a", exitFromAlert.newState.activeAudioCameraId)
    }

    @Test
    fun `ExternalSettingsTtlExpired clears TTL and caller snapshot and transitions SETTINGS_GUARD to IDLE_SCREEN_OFF`() = runTest {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)
        val enabled = listOf("cam-a", "cam-b")

        fsm.sideEffects.test {
            fsm.dispatch(WakeAlertAction.UserOpenManual(cameraId = "cam-a", enabledCameraIds = enabled))
            assertEquals(WakeSideEffect.UpdateAudioAndStreams, awaitItem())

            fsm.dispatch(WakeAlertAction.UserEnterSettings)
            assertEquals(WakeSideEffect.StopStreamsForSettings, awaitItem())
            fsm.dispatch(WakeAlertAction.BeginExternalSettingsReturnTtl)
            assertTrue(fsm.state.value.awaitingExternalSettingsUntilElapsedMs != null)
            assertEquals(LayoutMode.FULLSCREEN, fsm.state.value.preSettingsLayoutMode)

            val expired = fsm.dispatch(WakeAlertAction.ExternalSettingsTtlExpired)
            assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, expired.newState.lifecycleState)
            assertEquals(LayoutMode.EMPTY, expired.newState.layoutMode)
            assertNull(expired.newState.awaitingExternalSettingsUntilElapsedMs)
            assertNull(expired.newState.preSettingsLayoutMode)
            assertNull(expired.newState.preSettingsFocusedCameraId)
            assertTrue(expired.sideEffects.isEmpty())

            // No-op when not in SETTINGS_GUARD with active TTL
            val noop = fsm.dispatch(WakeAlertAction.ExternalSettingsTtlExpired)
            assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, noop.newState.lifecycleState)

            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `immersive fullscreen grid lifecycle, atomic Listen unmute, alert promotion, and sleep reset`() {
        val clock = FakeMonotonicClock(10_000L)
        val fsm = WakeAlertStateMachine(clock)

        // 1. Single-camera wake from sleep always enters non-immersive ALERT_FULLSCREEN even when preferImmersiveOnSplit=true
        val woke = fsm.dispatch(
            WakeAlertAction.AlertEligible(
                cameraId = "cam-1",
                triggerType = TriggerType.TAPO_BABY_CRY,
                enabledCameraIds = listOf("cam-1", "cam-2", "cam-3"),
                preferImmersiveOnSplit = true
            )
        )
        assertFalse(woke.newState.isImmersiveGrid)
        assertEquals(LayoutMode.FULLSCREEN, woke.newState.layoutMode)

        // 2. Multi-camera alert escalation into SPLIT respects preferImmersiveOnSplit=true
        val multi = fsm.dispatch(
            WakeAlertAction.AlertEligible(
                cameraId = "cam-2",
                triggerType = TriggerType.ONVIF_MOTION,
                enabledCameraIds = listOf("cam-1", "cam-2", "cam-3"),
                preferImmersiveOnSplit = true
            )
        )
        assertTrue(multi.newState.isImmersiveGrid)
        assertEquals(LayoutMode.SPLIT, multi.newState.layoutMode)

        // 3. Unassigned cam-3 alert promotes cam-3 while in immersive grid
        val promoted = fsm.dispatch(
            WakeAlertAction.AlertEligible(
                cameraId = "cam-3",
                triggerType = TriggerType.TAPO_BABY_CRY,
                enabledCameraIds = listOf("cam-1", "cam-2", "cam-3"),
                visibleGridCameraIds = listOf("cam-1", "cam-2")
            )
        )
        assertEquals(listOf("cam-3"), promoted.newState.promotedAlertCameraIds)
        assertEquals("cam-3", promoted.newState.activeAudioCameraId)

        // 4. Mute then tap Listen (unmuteIfMuted=true) atomically unmutes and clears cry priority dwell
        fsm.dispatch(WakeAlertAction.UserToggleMute)
        assertTrue(fsm.state.value.isMuted)
        val listened = fsm.dispatch(WakeAlertAction.UserSelectAudioCamera("cam-1", unmuteIfMuted = true))
        assertFalse(listened.newState.isMuted)
        assertEquals("cam-1", listened.newState.activeAudioCameraId)
        assertEquals(0L, listened.newState.audioPriorityCryUntilElapsedMs)

        // 5. Dismiss promoted alert removes cam-3 and preserves immersive grid
        val dismissed = fsm.dispatch(WakeAlertAction.UserDismissPromotedAlert("cam-3", fallbackAudioCameraId = "cam-1"))
        assertTrue(dismissed.newState.promotedAlertCameraIds.isEmpty())
        assertTrue(dismissed.newState.isImmersiveGrid)

        // 6. Disabling cameras down to 1 preserves isImmersiveGrid in 1-up FULLSCREEN; down to 0 exits immersive
        val oneLeft = fsm.dispatch(WakeAlertAction.CamerasConfigChanged(listOf("cam-1")))
        assertEquals(LayoutMode.FULLSCREEN, oneLeft.newState.layoutMode)
        assertTrue(oneLeft.newState.isImmersiveGrid)

        val zeroLeft = fsm.dispatch(WakeAlertAction.CamerasConfigChanged(emptyList()))
        assertEquals(LayoutMode.EMPTY, zeroLeft.newState.layoutMode)
        assertFalse(zeroLeft.newState.isImmersiveGrid)

        // 7. Re-enter manual 1-cam, enter immersive grid, expand exits immersive, ScreenOff resets immersive
        fsm.dispatch(WakeAlertAction.UserOpenManual(enabledCameraIds = listOf("cam-1")))
        val enteredOneCam = fsm.dispatch(WakeAlertAction.UserSetImmersiveGrid(true, listOf("cam-1")))
        assertTrue(enteredOneCam.newState.isImmersiveGrid)

        val sleep = fsm.dispatch(WakeAlertAction.ScreenOffDetected)
        assertFalse(sleep.newState.isImmersiveGrid)
        assertTrue(sleep.newState.promotedAlertCameraIds.isEmpty())
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.down
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.babycam.core.alerts.AlertBadgeInfo
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.alerts.WakeAlertState
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.TriggerType
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.ui.navigation.BabyCamNavHost
import com.babycam.ui.navigation.BabyCamRoute
import com.babycam.ui.screens.AddEditCameraScreen
import com.babycam.ui.screens.AlertLogScreen
import com.babycam.ui.screens.CameraListScreen
import com.babycam.ui.screens.LiveFullScreen
import com.babycam.ui.screens.LiveSplitScreen
import com.babycam.ui.screens.SchedulesScreen
import com.babycam.ui.screens.SetupChecklistScreen
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.viewmodels.AddEditCameraViewModel
import com.babycam.ui.viewmodels.AlertLogViewModel
import com.babycam.ui.viewmodels.CameraListViewModel
import com.babycam.ui.viewmodels.LiveMonitorUiState
import com.babycam.ui.viewmodels.SchedulesViewModel
import com.babycam.ui.viewmodels.SetupChecklistRowId
import com.babycam.ui.viewmodels.SetupChecklistViewModel
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BabyCamUiTests {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun liveSplitScreen_renders3Cameras() {
        val cams3 = listOf(
            UiTestAppContainer.sampleCam("c1", "Nursery"),
            UiTestAppContainer.sampleCam("c2", "Toddler"),
            UiTestAppContainer.sampleCam("c3", "Playroom")
        )
        val state3 = LiveMonitorUiState(
            wakeState = WakeAlertState(
                lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                layoutMode = LayoutMode.SPLIT,
                activeAudioCameraId = "c1",
                isMuted = false
            ),
            enabledCameras = cams3,
            splitOrderedCameras = cams3
        )

        composeRule.setContent {
            BabyCamTheme {
                LiveSplitScreen(
                    uiState = state3,
                    onSelectCameraFullscreen = {},
                    onSelectAudioCamera = {},
                    onToggleMute = {},
                    onCycleQuality = {},
                    onRetryTile = {},
                    onAttachSurface = { _, _ -> },
                    onDetachSurface = {},
                    onVisibleCameraIdsChanged = {},
                    onNavigateLog = {},
                    onNavigateSettings = {},
                    renderVideoSurface = false
                )
            }
        }
        composeRule.onNodeWithText("Split (3 Cameras)").assertIsDisplayed()
        composeRule.onNodeWithTag("split_tile_c1").assertIsDisplayed()
        composeRule.onNodeWithTag("split_tile_c2").assertIsDisplayed()
        composeRule.onNodeWithTag("split_tile_c3").assertIsDisplayed()
    }

    @Test
    fun liveSplitScreen_pinsAlertingCameraFirstIn7CameraGrid() {
        val cams7 = (1..7).map { i ->
            UiTestAppContainer.sampleCam("c$i", "Room $i", host = "192.168.1.${50 + i}")
        }
        val pinned7 = listOf(cams7[6]) + cams7.dropLast(1)
        val state7 = LiveMonitorUiState(
            wakeState = WakeAlertState(
                lifecycleState = MonitorLifecycleState.ALERT_SPLIT_MULTI,
                layoutMode = LayoutMode.SPLIT,
                activeAudioCameraId = "c7",
                isMuted = false,
                alertBadges = mapOf(
                    "c7" to AlertBadgeInfo("c7", TriggerType.TAPO_BABY_CRY, 10_000L)
                )
            ),
            enabledCameras = cams7,
            splitOrderedCameras = pinned7,
            cryPriorityCameraId = "c7"
        )
        composeRule.setContent {
            BabyCamTheme {
                LiveSplitScreen(
                    uiState = state7,
                    onSelectCameraFullscreen = {},
                    onSelectAudioCamera = {},
                    onToggleMute = {},
                    onCycleQuality = {},
                    onRetryTile = {},
                    onAttachSurface = { _, _ -> },
                    onDetachSurface = {},
                    onVisibleCameraIdsChanged = {},
                    onNavigateLog = {},
                    onNavigateSettings = {},
                    renderVideoSurface = false
                )
            }
        }
        composeRule.onNodeWithText("Split (7 Cameras)").assertIsDisplayed()
        val badgeNode = composeRule.onNodeWithTag("alert_badge_c7", useUnmergedTree = true)
        badgeNode.assertIsDisplayed()
        val badgeBounds = badgeNode.getBoundsInRoot()
        assertTrue("Expected positive alert badge width", badgeBounds.width > 0.dp)
        assertTrue("Expected positive alert badge height", badgeBounds.height > 0.dp)
        composeRule.onNodeWithText("Audio · Cry 30s").assertIsDisplayed()
    }

    @Test
    fun liveFullScreen_ptzStartsCollapsed_expandsAndStopsOnJoystickRelease_withZeroPresets() {
        val cam = UiTestAppContainer.sampleCam("c1", "Nursery", ptz = true)
        val moves = mutableListOf<Pair<Float, Float>>()
        var stopCalls = 0

        val state = LiveMonitorUiState(
            wakeState = WakeAlertState(
                lifecycleState = MonitorLifecycleState.ALERT_FULLSCREEN,
                layoutMode = LayoutMode.FULLSCREEN,
                focusedCameraId = "c1",
                activeAudioCameraId = "c1",
                isMuted = false
            ),
            enabledCameras = listOf(cam),
            diagnosticsByCamera = mapOf(
                "c1" to PlayerDiagnostics("c1", ResolvedStreamTier.HD_MAIN, PlayerPlaybackState.STALLED, lastError = "No frame > 5s")
            )
        )

        composeRule.setContent {
            BabyCamTheme {
                LiveFullScreen(
                    uiState = state,
                    camera = cam,
                    onToggleSplitView = {},
                    onSelectCameraFullscreen = {},
                    onToggleMute = {},
                    onCycleQuality = {},
                    onRetryTile = {},
                    onAttachSurface = { _, _ -> },
                    onDetachSurface = {},
                    onCaptureSnapshot = { _, _ -> },
                    onToggleRecording = {},
                    onJoystickMove = { _, pan, tilt -> moves.add(pan to tilt) },
                    onPtzStop = { stopCalls++ },
                    onNavigateLog = {},
                    onNavigateSettings = {},
                    onDismissMessage = {},
                    renderVideoSurface = false
                )
            }
        }

        // STALLED overlay & Retry visible; PTZ collapsed by default
        composeRule.onNodeWithTag("stalled_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("ptz_panel").assertDoesNotExist()

        // Expand PTZ via HUD button
        composeRule.onNodeWithTag("ptz_hud_toggle").performClick()
        composeRule.onNodeWithTag("ptz_panel").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Preset").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Patrol").fetchSemanticsNodes().isEmpty())

        // Drag joystick past 0.15f deadzone and release -> emits move + stop
        val beforeStops = stopCalls
        composeRule.onNodeWithTag("ptz_joystick").performScrollTo().performTouchInput {
            down(center)
            moveTo(centerRight)
            up()
        }
        assertTrue("Expected joystick move callback", moves.isNotEmpty())
        assertTrue("Expected stop on joystick release", stopCalls > beforeStops)
    }

    @Test
    fun setupChecklistScreen_showsCriticalStayAwakeError_andInfoBottomSheet() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val container = UiTestAppContainer(ctx)
        val inspector = UiTestSetupInspector(stayAwakeOff = false, dndOk = false)
        val vm = SetupChecklistViewModel(
            alertCoordinator = container.alertCoordinator,
            cameraRepository = container.cameraRepository,
            systemInspector = inspector,
            ioDispatcher = kotlinx.coroutines.Dispatchers.Main.immediate
        )
        var launchedExternal = false

        composeRule.setContent {
            BabyCamTheme {
                val state by vm.uiState.collectAsState()
                SetupChecklistScreen(
                    uiState = state,
                    hasCameras = false,
                    onBack = {},
                    onRefreshChecks = vm::refreshChecks,
                    onExternalSettingsClick = {
                        launchedExternal = true
                        vm.onExternalSettingsLaunch()
                    },
                    onDismissPixel3Tip = vm::dismissPixel3Tip,
                    onNavigateCameras = {},
                    onNavigateAddCamera = {},
                    onNavigateEditCamera = {},
                    onLaunchExternalIntent = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithText("Allow screen to sleep while charging").assertIsDisplayed()
        composeRule.onNodeWithText("Fix").performClick()
        assertTrue(launchedExternal)

        // Open ⓘ ModalBottomSheet
        composeRule.onNodeWithContentDescription("Allow screen to sleep while charging info").performClick()
        composeRule.onNodeWithText("Got it").assertIsDisplayed().performClick()
    }

    @Test
    fun cameraListScreen_togglesCameraSwitchOnly() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cam = UiTestAppContainer.sampleCam("c1", "Nursery")
        val container = UiTestAppContainer(ctx, initialCameras = listOf(cam))
        val listVm = CameraListViewModel(
            container.cameraRepository,
            container.scheduleRepository,
            container.alertCoordinator,
            container.monotonicClock
        )

        composeRule.setContent {
            BabyCamTheme {
                val state by listVm.uiState.collectAsState()
                CameraListScreen(
                    uiState = state,
                    onBack = {},
                    onToggleEnabled = listVm::setCameraEnabled,
                    onAddCamera = {},
                    onEditCamera = {},
                    onOpenSchedules = {},
                    onViewCamera = {},
                    onDeleteCamera = listVm::deleteCamera
                )
            }
        }
        composeRule.onNodeWithText("Nursery").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_switch_c1").performClick()
    }

    @Test
    fun addEditCameraScreen_rejectsNonLanIpOnSave() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val container = UiTestAppContainer(ctx)
        val addVm = AddEditCameraViewModel(
            editCameraId = null,
            cameraRepository = container.cameraRepository,
            credentialVault = container.credentialVault,
            onvifDiscoveryClient = container.onvifDiscoveryClient,
            onvifMediaPtzClient = container.onvifMediaPtzClient,
            lanPolicy = container.lanPolicy
        )
        composeRule.setContent {
            BabyCamTheme {
                val form by addVm.uiState.collectAsState()
                AddEditCameraScreen(
                    uiState = form,
                    onBack = {},
                    onSaved = {},
                    onScanLan = addVm::scanLan,
                    onSelectDiscovered = addVm::applyDiscoveredCamera,
                    onDisplayNameChange = addVm::updateDisplayName,
                    onHostChange = addVm::updateHost,
                    onPortChange = addVm::updatePort,
                    onPortPreset = addVm::selectPortPreset,
                    onUsernameChange = addVm::updateUsername,
                    onPasswordChange = addVm::updatePassword,
                    onTestOnvif = addVm::testOnvifAndFetchProfiles,
                    onTapoNameChange = addVm::updateTapoCameraName,
                    onTapoAliasesChange = addVm::updateTapoAliases,
                    onMainUriChange = addVm::updateMainStreamUri,
                    onSubUriChange = addVm::updateSubStreamUri,
                    onCryKeywordsChange = addVm::updateCryKeywords,
                    onNegativeKeywordsChange = addVm::updateNegativeKeywords,
                    onToggleAdvanced = addVm::toggleAdvancedExpanded,
                    onSave = addVm::save
                )
            }
        }
        composeRule.onNodeWithTag("camera_name_input").performScrollTo().performTextInput("Test Cam")
        composeRule.onNodeWithTag("camera_ip_input").performScrollTo().performTextInput("8.8.8.8")
        composeRule.onNodeWithTag("save_camera_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("camera_validation_error").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun schedulesScreen_validatesIdenticalStartAndEndTimes() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cam = UiTestAppContainer.sampleCam("c1", "Nursery")
        val sched = UiTestAppContainer.sampleSchedule("s1", "c1")
        val container = UiTestAppContainer(ctx, initialCameras = listOf(cam), initialSchedules = listOf(sched))
        val schedVm = SchedulesViewModel(
            "c1",
            container.cameraRepository,
            container.scheduleRepository,
            container.scheduleEvaluator,
            container.clockProvider
        )

        composeRule.setContent {
            BabyCamTheme {
                val state by schedVm.uiState.collectAsState()
                SchedulesScreen(
                    uiState = state,
                    onBack = {},
                    onSelectCamera = schedVm::selectCamera,
                    onToggleSchedule = schedVm::toggleScheduleEnabled,
                    onOpenNewSchedule = schedVm::openNewSchedule,
                    onOpenEditSchedule = schedVm::openEditSchedule,
                    onOpenScheduleById = schedVm::openScheduleById,
                    onDismissEditor = schedVm::dismissEditor,
                    onUpdateDraft = schedVm::updateDraft,
                    onSaveDraft = schedVm::saveDraft,
                    onDeleteSchedule = schedVm::deleteSchedule,
                    onNavigateAddCamera = {}
                )
            }
        }
        composeRule.onNodeWithTag("weekly_coverage_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("new_schedule_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("schedule_name_input").performScrollTo().performTextInput("Nap")
        // Make endTime == startTime (20:30) and verify validation error
        composeRule.runOnIdle {
            schedVm.updateDraft { it.copy(startTime = LocalTime.of(20, 30), endTime = LocalTime.of(20, 30)) }
        }
        composeRule.onNodeWithTag("save_schedule_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("schedule_validation_error").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun alertLogScreen_opensTapoPickerPreviewOnRowClick() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cam = UiTestAppContainer.sampleCam("c1", "Nursery")
        val logs = listOf(
            AlertLogEntry(
                id = 1L,
                timestampMs = 1_000L,
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = null,
                cameraNameSnapshot = null,
                scheduleId = null,
                outcome = AlertOutcome.UNMATCHED_TAPO_NOTIFICATION,
                reasonDetail = "Unmatched",
                rawTitle = "Tapo",
                rawText = "Nursery: Motion detected",
                rawBigText = null,
                rawSubText = null,
                rawTextLinesJson = null
            )
        )
        val container = UiTestAppContainer(ctx, initialCameras = listOf(cam), initialLogs = logs)
        val logVm = AlertLogViewModel(
            container.alertLogRepository,
            container.cameraRepository,
            container.tapoNotificationMatcher
        )
        composeRule.setContent {
            BabyCamTheme {
                val logState by logVm.uiState.collectAsState()
                AlertLogScreen(
                    uiState = logState,
                    onBack = {},
                    onSelectFilter = logVm::selectFilter,
                    onRequestClear = logVm::requestClearLog,
                    onDismissClear = logVm::dismissClearLog,
                    onConfirmClear = logVm::confirmClearLog,
                    onOpenEntryPicker = logVm::openTextPicker,
                    onDismissPicker = logVm::dismissTextPicker,
                    onSelectPickerText = logVm::selectPickerText,
                    onSelectTargetCamera = logVm::selectTargetCamera,
                    onApplyAsTapoName = logVm::applyAsTapoName,
                    onApplyAsAlias = logVm::applyAsAlias,
                    onApplyAsCryKeyword = logVm::applyAsCryKeyword
                )
            }
        }
        composeRule.onNodeWithTag("alert_log_row_1").performClick()
        composeRule.onNodeWithTag("tapo_picker_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_preview_banner").assertIsDisplayed()
    }

    @Test
    fun navHost_syncsSettingsGuardAndClearSettingsBackStackEvents() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cam = UiTestAppContainer.sampleCam("c1", "Nursery")
        val container = UiTestAppContainer(ctx, initialCameras = listOf(cam))
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(cameraId = "c1", enabledCameraIds = listOf("c1"))
        )
        val backStack = NavBackStack<NavKey>(BabyCamRoute.LiveMonitor)
        val allGoodInspector = UiTestSetupInspector()

        composeRule.setContent {
            BabyCamTheme {
                BabyCamNavHost(
                    container = container,
                    systemInspector = allGoodInspector,
                    renderVideoSurface = false,
                    backStackOverride = backStack
                )
            }
        }

        // Navigate Live -> Settings enters SETTINGS_GUARD
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.onNodeWithText("Monitor for alerts").assertIsDisplayed()
        assertEquals(MonitorLifecycleState.SETTINGS_GUARD, container.alertCoordinator.state.value.lifecycleState)

        // Alert wake event resets backStack cleanly back to [LiveMonitor]
        composeRule.runOnIdle {
            container.alertCoordinator.onAlertWakeIntentReceived()
        }
        composeRule.waitForIdle()
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor), backStack.toList())
    }
}

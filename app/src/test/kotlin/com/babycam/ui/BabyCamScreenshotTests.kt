/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.babycam.core.alerts.AlertBadgeInfo
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertState
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.ui.screens.GlobalSettingsScreen
import com.babycam.ui.screens.GridConfigurationContent
import com.babycam.ui.screens.LiveFullScreen
import com.babycam.ui.screens.LiveImmersiveGridScreen
import com.babycam.ui.screens.LiveSplitScreen
import com.babycam.ui.screens.SchedulesScreen
import com.babycam.ui.screens.SetupChecklistScreen
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.viewmodels.CoverageMode
import com.babycam.ui.viewmodels.CoverageSegment
import com.babycam.ui.viewmodels.DayCoverageRow
import com.babycam.ui.viewmodels.GlobalSettingsUiState
import com.babycam.ui.viewmodels.LiveMonitorUiState
import com.babycam.ui.viewmodels.SchedulesUiState
import com.babycam.ui.viewmodels.SetupChecklistItem
import com.babycam.ui.viewmodels.SetupChecklistRowId
import com.babycam.ui.viewmodels.SetupChecklistUiState
import com.babycam.ui.viewmodels.SetupExternalTarget
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.DayOfWeek
import java.time.LocalTime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w900dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BabyCamSizeMatrixScreenshotTests(
    private val widthDp: Int,
    private val heightDp: Int
) {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun liveFullScreen_sizeMatrix_rendersCleanly() {
        val cam1 = sampleCam("c1", "Nursery Crib", ptz = true)
        val cam2 = sampleCam("c2", "Toddler Bed", host = "192.168.1.51")
        val state = LiveMonitorUiState(
            wakeState = WakeAlertState(
                lifecycleState = MonitorLifecycleState.ALERT_FULLSCREEN,
                layoutMode = LayoutMode.FULLSCREEN,
                focusedCameraId = "c1",
                activeAudioCameraId = "c1",
                isMuted = false,
                recordingCameraIds = setOf("c1"),
                alertBadges = mapOf("c1" to AlertBadgeInfo("c1", TriggerType.TAPO_BABY_CRY, 10_000L))
            ),
            enabledCameras = listOf(cam1, cam2),
            diagnosticsByCamera = mapOf(
                "c1" to PlayerDiagnostics(
                    cameraId = "c1",
                    activeTier = ResolvedStreamTier.HD_MAIN,
                    state = PlayerPlaybackState.STALLED,
                    lastError = "No video frame > 5s"
                )
            ),
            recordingElapsedSecByCamera = mapOf("c1" to 14L)
        )

        composeRule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(widthDp.dp, heightDp.dp))
            ) {
                BabyCamTheme(darkTheme = true) {
                    LiveFullScreen(
                        uiState = state,
                        camera = cam1,
                        onToggleSplitView = {},
                        onSelectCameraFullscreen = {},
                        onToggleMute = {},
                        onCycleQuality = {},
                        onRetryTile = {},
                        onAttachSurface = { _, _ -> },
                        onDetachSurface = {},
                        onCaptureSnapshot = { _, _ -> },
                        onToggleRecording = {},
                        onJoystickMove = { _, _, _ -> },
                        onPtzStop = {},
                        onNavigateLog = {},
                        onNavigateSettings = {},
                        onDismissMessage = {},
                        renderVideoSurface = false
                    )
                }
            }
        }

        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/LiveFullScreen_${widthDp}x${heightDp}.png"
        )
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}x{1}")
        fun sizes(): List<Array<Any>> = listOf(400, 610, 900).flatMap { w ->
            listOf(400, 500, 1000).map { h -> arrayOf<Any>(w, h) }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h500dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BabyCamStateAndThemeScreenshotTests {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun liveSplitScreen_7CamerasAlertPinned_dark400x500() {
        val cams = (1..7).map { i ->
            sampleCam("c$i", "Room $i", host = "192.168.1.${50 + i}")
        }
        val pinned = listOf(cams[6]) + cams.dropLast(1)
        val state = LiveMonitorUiState(
            wakeState = WakeAlertState(
                lifecycleState = MonitorLifecycleState.ALERT_SPLIT_MULTI,
                layoutMode = LayoutMode.SPLIT,
                activeAudioCameraId = "c7",
                isMuted = false,
                alertBadges = mapOf("c7" to AlertBadgeInfo("c7", TriggerType.TAPO_BABY_CRY, 10_000L))
            ),
            enabledCameras = cams,
            splitOrderedCameras = pinned,
            cryPriorityCameraId = "c7"
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            BabyCamTheme(darkTheme = true) {
                LiveSplitScreen(
                    uiState = state,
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
        composeRule.mainClock.advanceTimeBy(16L)
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/LiveSplitScreen_7CamAlertPinned_dark.png"
        )
    }

    @Test
    fun schedulesScreen_weeklyCoverageStrip_darkAndFontScale15() {
        val cam = sampleCam("c1", "Nursery Crib")
        val sched = CameraSchedule(
            id = "s1",
            cameraId = "c1",
            name = "Weeknight Sleep",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY),
            startTime = LocalTime.of(20, 30),
            endTime = LocalTime.of(7, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION)
        )
        val uiState = SchedulesUiState(
            cameras = listOf(cam),
            selectedCameraId = "c1",
            selectedCameraSchedules = listOf(sched),
            weeklyCoverage = DayOfWeek.entries.map { day ->
                DayCoverageRow(
                    dayOfWeek = day,
                    segments = listOf(
                        CoverageSegment(0, 420, CoverageMode.BOTH, "s1"),
                        CoverageSegment(1230, 1440, CoverageMode.CRY, "s1")
                    )
                )
            },
            armedNowSummary = "Armed now: Baby Cry & Motion",
            isArmedNow = true,
            todayDayOfWeek = DayOfWeek.TUESDAY,
            nowMinutesOfDay = 21 * 60 + 42,
            nowDisplayLabel = "Tue 21:42"
        )

        composeRule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(400.dp, 500.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)
            ) {
                BabyCamTheme(darkTheme = true) {
                    SchedulesScreen(
                        uiState = uiState,
                        onBack = {},
                        onSelectCamera = {},
                        onToggleSchedule = { _, _ -> },
                        onOpenNewSchedule = { _, _, _ -> },
                        onOpenEditSchedule = {},
                        onOpenScheduleById = {},
                        onDismissEditor = {},
                        onUpdateDraft = {},
                        onSaveDraft = {},
                        onDeleteSchedule = {},
                        onNavigateAddCamera = {}
                    )
                }
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/SchedulesScreen_WeeklyStrip_font15.png"
        )
    }

    @Test
    fun setupChecklistScreen_criticalStayAwakeError_lightTheme400x500() {
        val state = SetupChecklistUiState(
            isLoaded = true,
            screenTimeoutLabel = "2 minutes",
            hasCriticalMissing = true,
            items = listOf(
                SetupChecklistItem(
                    id = SetupChecklistRowId.STAY_AWAKE_WHILE_CHARGING,
                    title = "Allow screen to sleep while charging",
                    subtitle = "Action needed: Developer Option \"Stay awake\" is ON (blocks auto-sleep)",
                    isOk = false,
                    isCritical = true,
                    primaryTarget = SetupExternalTarget.DEVELOPER_OPTIONS,
                    secondaryTarget = SetupExternalTarget.DISPLAY_SETTINGS,
                    secondaryLabel = "Display"
                ),
                SetupChecklistItem(
                    id = SetupChecklistRowId.NOTIFICATION_LISTENER,
                    title = "Read Tapo cry notifications",
                    subtitle = "Disabled — enable BabyCam in Notification Access",
                    isOk = false,
                    isCritical = true,
                    primaryTarget = SetupExternalTarget.NOTIFICATION_LISTENER,
                    android15Tip = "Sideloaded on Android 15: Allow restricted settings first."
                )
            )
        )

        composeRule.setContent {
            BabyCamTheme(darkTheme = false) {
                SetupChecklistScreen(
                    uiState = state,
                    hasCameras = true,
                    onBack = {},
                    onRefreshChecks = {},
                    onExternalSettingsClick = {},
                    onDismissPixel3Tip = {},
                    onNavigateCameras = {},
                    onNavigateAddCamera = {},
                    onNavigateEditCamera = {}
                )
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/SetupChecklistScreen_light_400x500.png"
        )
    }

    @Test
    fun globalSettingsScreen_darkTheme400x500() {
        val cam = sampleCam("c1", "Nursery Crib")
        val state = GlobalSettingsUiState(
            preferences = UserPreferences(),
            cameras = listOf(cam),
            screenTimeoutLabel = "2 minutes",
            advancedExpanded = true
        )

        composeRule.setContent {
            BabyCamTheme(darkTheme = true) {
                GlobalSettingsScreen(
                    uiState = state,
                    onBack = {},
                    onNavigateChecklist = {},
                    onNavigateCameras = {},
                    onNavigateSchedules = {},
                    onNavigateAlertLog = {},
                    onRefreshTimeout = {},
                    onExternalSettingsLaunch = {},
                    onMonitoringChanged = {},
                    onDefaultSplitAudioChanged = {},
                    onDebounceChanged = {},
                    onTapoPackageChanged = {},
                    onHoldWakeLockChanged = {},
                    onLogGroupedTapoChanged = {},
                    onIncludePasswordsChanged = {},
                    onToggleAdvanced = {},
                    onRequestExportPassphraseDialog = {},
                    onUpdateExportPassphrase = {},
                    onExportToUri = { _, _ -> },
                    onImportUri = { _, _ -> },
                    onUpdateImportPassphrase = {},
                    onSubmitImportPassphrase = {},
                    onApplyImport = {},
                    onDismissImportDialogs = {},
                    onDismissStatusMessage = {}
                )
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/GlobalSettingsScreen_dark_400x500.png"
        )
    }

    @Test
    fun liveImmersiveGrid_3UpFocusWithPromotedAlert_dark400x500() {
        val cams = listOf(
            sampleCam("c1", "Raphael", "192.168.1.50", ptz = true),
            sampleCam("c2", "Elena", "192.168.1.51"),
            sampleCam("c3", "Playroom", "192.168.1.52")
        )
        val state = LiveMonitorUiState(
            wakeState = WakeAlertState(
                lifecycleState = MonitorLifecycleState.ALERT_SPLIT_MULTI,
                layoutMode = LayoutMode.SPLIT,
                isImmersiveGrid = true,
                activeAudioCameraId = "c1",
                isMuted = false,
                alertBadges = mapOf("c3" to AlertBadgeInfo("c3", TriggerType.TAPO_BABY_CRY, 10_000L)),
                promotedAlertCameraIds = listOf("c3")
            ),
            allCameras = cams,
            enabledCameras = cams,
            fullscreenGridConfig = FullscreenGridConfig(
                preset = GridLayoutPreset.SPLIT_2,
                slots = listOf(GridSlotConfig(0, "c1"), GridSlotConfig(1, "c2"))
            )
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            BabyCamTheme(darkTheme = true) {
                LiveImmersiveGridScreen(
                    uiState = state,
                    showGridConfigSheet = false,
                    onExitImmersive = {},
                    onOpenGridConfig = {},
                    onSelectAudioCamera = { _, _ -> },
                    onToggleMute = {},
                    onCycleQuality = {},
                    onExpandCamera = {},
                    onDismissPromotedAlert = {},
                    onRetryTile = {},
                    onAttachSurface = { _, _ -> },
                    onDetachSurface = {},
                    renderVideoSurface = false
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(16L)
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/LiveImmersiveGrid_3UpPromoted_dark.png"
        )
    }

    @Test
    fun gridConfigurationSheet_spatialSlots_portraitAndLandscape() {
        val cams = listOf(
            sampleCam("c1", "Raphael", "192.168.1.50"),
            sampleCam("c2", "Elena", "192.168.1.51"),
            sampleCam("c3", "Playroom", "192.168.1.52"),
            sampleCam("c4", "Hallway", "192.168.1.53").copy(enabled = false)
        )
        val cfg = FullscreenGridConfig(
            preset = GridLayoutPreset.GRID_3_FOCUS,
            slots = listOf(
                GridSlotConfig(0, "c1"),
                GridSlotConfig(1, "c2"),
                GridSlotConfig(2, "c3"),
                GridSlotConfig(3, null)
            )
        )
        composeRule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(393.dp, 786.dp))
            ) {
                BabyCamTheme(darkTheme = true) {
                    GridConfigurationContent(
                        currentConfig = cfg,
                        allCameras = cams,
                        activeAudioCameraId = "c1",
                        onCancel = {},
                        onApply = {}
                    )
                }
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/GridConfigSheet_Spatial3Up_dark.png"
        )
    }
}

private fun sampleCam(
    id: String,
    name: String,
    host: String = "192.168.1.50",
    ptz: Boolean = false
) = CameraConfig(
    id = id,
    displayName = name,
    enabled = true,
    host = host,
    onvifPort = 2020,
    username = "admin",
    hasStoredPassword = true,
    mainStreamUri = "rtsp://$host:554/stream1",
    subStreamUri = "rtsp://$host:554/stream2",
    ptzSupported = ptz,
    ptzProfileToken = if (ptz) "profile_1" else null,
    onvifMotionSupported = true
)

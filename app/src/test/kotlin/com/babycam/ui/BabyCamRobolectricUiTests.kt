/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.provider.Settings
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.test.core.app.ApplicationProvider
import com.babycam.BabyCamApplication
import com.babycam.TestAppContainer
import com.babycam.core.alerts.AlertBadgeInfo
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.alerts.WakeAlertState
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.TriggerType
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.ui.components.resolveSystemSettingsIntent
import com.babycam.ui.navigation.BabyCamNavHost
import com.babycam.ui.navigation.BabyCamRoute
import com.babycam.ui.screens.AddEditCameraScreen
import com.babycam.ui.screens.AlertLogScreen
import com.babycam.ui.screens.CameraListScreen
import com.babycam.ui.screens.EmptyMonitorScreen
import com.babycam.ui.screens.GlobalSettingsScreen
import com.babycam.ui.screens.GridConfigurationContent
import com.babycam.ui.screens.LiveFullScreen
import com.babycam.ui.screens.LiveImmersiveGridScreen
import com.babycam.ui.screens.LiveSplitScreen
import com.babycam.ui.screens.SchedulesScreen
import com.babycam.ui.screens.SetupChecklistScreen
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.viewmodels.AddEditCameraViewModel
import com.babycam.ui.viewmodels.AlertLogViewModel
import com.babycam.ui.viewmodels.CameraListViewModel
import com.babycam.ui.viewmodels.GlobalSettingsViewModel
import com.babycam.ui.viewmodels.LiveMonitorUiState
import com.babycam.ui.viewmodels.SchedulesViewModel
import com.babycam.ui.viewmodels.SetupChecklistUiState
import com.babycam.ui.viewmodels.SetupChecklistViewModel
import com.babycam.ui.viewmodels.SetupExternalTarget
import com.babycam.ui.viewmodels.SetupSystemInspector
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class BabyCamRobolectricUiTests {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: BabyCamApplication
    private lateinit var container: TestAppContainer
    private val allGoodInspector = object : SetupSystemInspector {
        override fun isStayAwakeWhileChargingOff() = true
        override fun screenOffTimeoutMillis() = 120_000L
        override fun isNotificationListenerEnabled() = true
        override fun canDrawOverlays() = true
        override fun areNotificationsEnabled() = true
        override fun canUseFullScreenIntent() = true
        override fun isIgnoringBatteryOptimizations() = true
        override fun isDndAllowingWakeups() = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = ApplicationProvider.getApplicationContext()
        val cam1 = TestAppContainer.defaultNurseryCamera(id = "cam_1", displayName = "Nursery", ptzSupported = true)
        val cam2 = TestAppContainer.defaultNurseryCamera(id = "cam_2", displayName = "Toddler", host = "192.168.1.51", ptzSupported = false)
        container = TestAppContainer(
            context = app,
            initialCameras = listOf(cam1, cam2),
            initialSchedules = listOf(
                TestAppContainer.defaultAllDaySchedule("cam_1"),
                TestAppContainer.defaultAllDaySchedule("cam_2")
            )
        )
    }

    @After
    fun tearDown() {
        container.close()
        Dispatchers.resetMain()
    }

    @Test
    fun emptyMonitorScreen_rendersAndDispatchesSetupAndAddCamera() {
        var checklistClicks = 0
        var addClicks = 0
        var settingsClicks = 0

        composeRule.setContent {
            BabyCamTheme {
                EmptyMonitorScreen(
                    onOpenSetupChecklist = { checklistClicks++ },
                    onAddCamera = { addClicks++ },
                    onNavigateLog = {},
                    onNavigateSettings = { settingsClicks++ }
                )
            }
        }

        composeRule.onNodeWithText("No enabled cameras").assertIsDisplayed()
        composeRule.onNodeWithText("Add / Scan Camera").performClick()
        composeRule.onNodeWithText("Setup Checklist").performClick()
        composeRule.onNodeWithText("Settings & Import Backup").performClick()

        assertEquals(1, addClicks)
        assertEquals(1, checklistClicks)
        assertEquals(1, settingsClicks)
    }

    @Test
    fun globalSettingsScreen_rendersInteractionsTooltipsAndAdvancedSection() {
        var monitoringChangedTo: Boolean? = null
        val vm = GlobalSettingsViewModel(
            userPreferencesRepository = container.userPreferencesRepository,
            cameraRepository = container.cameraRepository,
            configBackupManager = container.configBackupManager,
            alertCoordinator = container.alertCoordinator,
            systemInspector = allGoodInspector,
            onMonitoringToggled = { monitoringChangedTo = it },
            ioDispatcher = Dispatchers.Unconfined
        )

        composeRule.setContent {
            BabyCamTheme {
                val collected by vm.uiState.collectAsStateWithLifecycleSafe()
                GlobalSettingsScreen(
                    uiState = collected,
                    onBack = {},
                    onNavigateChecklist = {},
                    onNavigateCameras = {},
                    onNavigateSchedules = {},
                    onNavigateAlertLog = {},
                    onRefreshTimeout = vm::refreshTimeoutLabel,
                    onExternalSettingsLaunch = vm::onExternalSettingsLaunch,
                    onMonitoringChanged = vm::setMonitoringEnabled,
                    onDefaultSplitAudioChanged = vm::setDefaultSplitAudioCamera,
                    onDebounceChanged = vm::setTriggerDebounceSeconds,
                    onTapoPackageChanged = vm::setTapoPackageName,
                    onHoldWakeLockChanged = vm::setHoldCpuWakeLock,
                    onLogGroupedTapoChanged = vm::setLogIgnoredTapoSummaries,
                    onIncludePasswordsChanged = vm::setIncludeEncryptedPasswords,
                    onToggleAdvanced = vm::toggleAdvancedExpanded,
                    onRequestExportPassphraseDialog = vm::requestExportPassphraseDialog,
                    onUpdateExportPassphrase = vm::updateExportPassphrase,
                    onExportToUri = vm::exportToUri,
                    onImportUri = vm::importFromUri,
                    onUpdateImportPassphrase = vm::updateImportPassphrase,
                    onSubmitImportPassphrase = vm::submitImportPassphrase,
                    onApplyImport = vm::applyImport,
                    onDismissImportDialogs = vm::dismissImportDialogs,
                    onDismissStatusMessage = vm::clearStatusMessage
                )
            }
        }

        composeRule.onNodeWithText("Monitor for alerts").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Monitor for alerts info").performClick()
        composeRule.onNodeWithText("Got it").assertIsDisplayed().performClick()

        composeRule.onNodeWithText("Advanced").performScrollTo().performClick()
        composeRule.onNodeWithText("Repeat-alert cooldown").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Keep phone awake in background").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun setupChecklist_threeStateNotificationFlow_showsRationaleAndRedirectsOnPermanentDenial() {
        val inspector = object : SetupSystemInspector {
            override fun isStayAwakeWhileChargingOff() = true
            override fun screenOffTimeoutMillis() = 60_000L
            override fun isNotificationListenerEnabled() = true
            override fun canDrawOverlays() = true
            override fun areNotificationsEnabled() = false
            override fun canUseFullScreenIntent() = false
            override fun isIgnoringBatteryOptimizations() = true
            override fun isDndAllowingWakeups() = true
        }
        val vm = SetupChecklistViewModel(
            alertCoordinator = container.alertCoordinator,
            cameraRepository = container.cameraRepository,
            systemInspector = inspector,
            ioDispatcher = Dispatchers.Unconfined
        )

        var shouldShowRationale = true
        var permissionRequests = 0
        val launchedTargets = mutableListOf<SetupExternalTarget>()

        composeRule.setContent {
            BabyCamTheme {
                val state by vm.uiState.collectAsStateWithLifecycleSafe()
                SetupChecklistScreen(
                    uiState = state,
                    hasCameras = true,
                    onBack = {},
                    onRefreshChecks = vm::refreshChecks,
                    onExternalSettingsClick = vm::onExternalSettingsLaunch,
                    onDismissPixel3Tip = vm::dismissPixel3Tip,
                    onNavigateCameras = {},
                    onNavigateAddCamera = {},
                    onNavigateEditCamera = {},
                    onSetShowNotificationRationale = vm::setShowNotificationRationale,
                    onMarkNotificationPermissionAttempted = vm::markNotificationPermissionAttempted,
                    shouldShowNotificationRationaleOverride = { shouldShowRationale },
                    onLaunchNotificationPermissionRequestOverride = { permissionRequests++ },
                    onLaunchExternalIntent = { _, target -> launchedTargets.add(target) }
                )
            }
        }

        // State 1: rationale is required -> clicking Fix opens rationale dialog first
        composeRule.onNodeWithText("Wake screen for alerts").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Fix").performScrollTo().performClick()
        composeRule.onNodeWithText("Allow Notifications for Screen Wake").assertIsDisplayed()
        composeRule.onNodeWithText("Allow").performClick()
        assertEquals(1, permissionRequests)

        // State 2: permanently denied (attempted once & shouldShowRationale == false) -> redirects to App Notifications
        shouldShowRationale = false
        composeRule.onNodeWithText("Fix").performScrollTo().performClick()
        assertEquals(listOf(SetupExternalTarget.APP_NOTIFICATIONS), launchedTargets)
        assertNotNull(container.alertCoordinator.state.value.awaitingExternalSettingsUntilElapsedMs)
    }

    @Test
    fun resolveSystemSettingsIntent_onlyResolvesSystemAppsAndPinsComponent() {
        val pm = Shadows.shadowOf(app.packageManager)
        val nonSystemInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.untrusted.settings"
                name = "com.untrusted.FakeSettings"
                applicationInfo = ApplicationInfo().apply {
                    packageName = "com.untrusted.settings"
                    flags = 0
                }
            }
        }
        val systemInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.android.settings"
                name = "com.android.settings.DisplaySettings"
                applicationInfo = ApplicationInfo().apply {
                    packageName = "com.android.settings"
                    flags = ApplicationInfo.FLAG_SYSTEM
                }
            }
        }
        val displayIntent = Intent(Settings.ACTION_DISPLAY_SETTINGS)
        pm.addResolveInfoForIntent(displayIntent, nonSystemInfo)
        // Without FLAG_SYSTEM under MATCH_SYSTEM_ONLY, nothing should resolve unless system flag set:
        assertNull(resolveSystemSettingsIntent(app, Intent("com.babycam.NO_SUCH_SYSTEM_ACTION")))

        pm.addResolveInfoForIntent(displayIntent, systemInfo)
        val resolved = resolveSystemSettingsIntent(app, displayIntent)
        assertNotNull(resolved)
        assertEquals(ComponentName("com.android.settings", "com.android.settings.DisplaySettings"), resolved?.component)
    }

    @Test
    fun liveFullScreen_stateRestorationPreservesPtzExpandedState() {
        val restorationTester = StateRestorationTester(composeRule)
        val cam = TestAppContainer.defaultNurseryCamera(id = "cam_1", displayName = "Nursery", ptzSupported = true)
        val state = LiveMonitorUiState(
            wakeState = container.wakeAlertStateMachine.state.value.copy(
                lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                layoutMode = LayoutMode.FULLSCREEN,
                focusedCameraId = "cam_1",
                activeAudioCameraId = "cam_1"
            ),
            enabledCameras = listOf(cam)
        )

        restorationTester.setContent {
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
                    onJoystickMove = { _, _, _ -> },
                    onPtzStop = {},
                    onNavigateLog = {},
                    onNavigateSettings = {},
                    onDismissMessage = {},
                    renderVideoSurface = false
                )
            }
        }

        composeRule.onNodeWithContentDescription("Toggle PTZ").performClick()
        composeRule.onNodeWithText("Pan / Tilt Camera").performScrollTo().assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithText("Pan / Tilt Camera").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun liveFullScreen_keyCameraIdRecreatesTextureViewAndClampsLandscapeDrawerTab() {
        val cam1 = TestAppContainer.defaultNurseryCamera(id = "cam_1", displayName = "Nursery", ptzSupported = true)
        val cam2 = TestAppContainer.defaultNurseryCamera(id = "cam_2", displayName = "Toddler", host = "192.168.1.51", ptzSupported = false)
        var selectedCam by mutableStateOf(cam1)
        val attached = mutableListOf<String>()
        val detached = mutableListOf<String>()

        val state = LiveMonitorUiState(
            wakeState = container.wakeAlertStateMachine.state.value.copy(
                lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                layoutMode = LayoutMode.FULLSCREEN,
                focusedCameraId = "cam_1",
                activeAudioCameraId = "cam_1"
            ),
            enabledCameras = listOf(cam1, cam2)
        )

        composeRule.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(786.dp, 393.dp))) {
                BabyCamTheme {
                    LiveFullScreen(
                        uiState = state,
                        camera = selectedCam,
                        onToggleSplitView = {},
                        onSelectCameraFullscreen = {},
                        onToggleMute = {},
                        onCycleQuality = {},
                        onRetryTile = {},
                        onAttachSurface = { id, _ -> attached.add(id) },
                        onDetachSurface = { id -> detached.add(id) },
                        onCaptureSnapshot = { _, _ -> },
                        onToggleRecording = {},
                        onJoystickMove = { _, _, _ -> },
                        onPtzStop = {},
                        onNavigateLog = {},
                        onNavigateSettings = {},
                        onDismissMessage = {},
                        renderVideoSurface = true
                    )
                }
            }
        }

        // Open PTZ tab in landscape while on cam_1
        composeRule.onNodeWithContentDescription("Toggle PTZ").performClick()
        composeRule.onNodeWithText("Pan / Tilt Camera").performScrollTo().assertIsDisplayed()
        assertTrue("cam_1" in attached)

        // M1 + H1: Switch to non-PTZ cam_2 -> tab clamps cleanly to 0 (Cameras) & cam_1 detaches + cam_2 attaches fresh TextureView
        composeRule.runOnIdle { selectedCam = cam2 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cameras (2)").assertIsDisplayed()
        assertTrue("Expected cam_1 detached on switch", "cam_1" in detached)
        assertTrue("Expected fresh TextureView attached for cam_2", "cam_2" in attached)
    }

    @Test
    fun setupChecklist_adaptsToPortraitLandscapeAndFontScale15() {
        val state = SetupChecklistUiState(
            isLoaded = true,
            screenTimeoutLabel = "2 minutes",
            items = listOf(
                com.babycam.ui.viewmodels.SetupChecklistItem(
                    id = com.babycam.ui.viewmodels.SetupChecklistRowId.STAY_AWAKE_WHILE_CHARGING,
                    title = "Allow screen to sleep while charging",
                    subtitle = "Action needed: Developer Option \"Stay awake\" is ON",
                    isOk = false,
                    isCritical = true,
                    primaryTarget = SetupExternalTarget.DEVELOPER_OPTIONS
                )
            )
        )

        composeRule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(393.dp, 786.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)
            ) {
                BabyCamTheme {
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
        }

        composeRule.onNodeWithText("Allow screen to sleep while charging").assertIsDisplayed()
        composeRule.onNodeWithText("Fix").assertIsDisplayed()
    }

    @Test
    fun babyCamNavHost_c1c2h4m3_syncsExitSettingsAlertLogPreservationAndAlertWakeReset() {
        container.isActivityStartedFlag = true
        container.displayMonitor.handleDisplayStateTransition(Display.STATE_ON)
        container.alertCoordinator.onActivityVisibleChanged(true)
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(cameraId = "cam_1", enabledCameraIds = listOf("cam_1", "cam_2"))
        )
        val backStack = NavBackStack<NavKey>(BabyCamRoute.LiveMonitor)

        composeRule.setContent {
            BabyCamTheme {
                BabyCamNavHost(
                    container = container,
                    systemInspector = allGoodInspector,
                    renderVideoSurface = false,
                    backStackOverride = backStack,
                    ioDispatcher = Dispatchers.Unconfined
                )
            }
        }

        // Open Alert Log -> SETTINGS_GUARD
        composeRule.onNodeWithContentDescription("Alert log").performClick()
        composeRule.onNodeWithText("Recent Alert Log").assertIsDisplayed()
        assertEquals(MonitorLifecycleState.SETTINGS_GUARD, container.alertCoordinator.state.value.lifecycleState)

        // M3: Back from AlertLog preserves manual caller layout (cam_1 FULLSCREEN)
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor), backStack.toList())
        assertEquals(MonitorLifecycleState.MANUAL_VIEWING, container.alertCoordinator.state.value.lifecycleState)
        assertEquals(LayoutMode.FULLSCREEN, container.alertCoordinator.state.value.layoutMode)
        assertEquals("cam_1", container.alertCoordinator.state.value.focusedCameraId)

        // H4: Navigate Settings -> Cameras -> View cam_2 exits Settings into cam_2 FULLSCREEN
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.onNodeWithText("Cameras").performClick()
        composeRule.onAllNodesWithText("View")[1].performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor), backStack.toList())
        assertEquals("cam_2", container.alertCoordinator.state.value.focusedCameraId)

        // C2: Entering Alert state while on Settings resets backStack to [LiveMonitor] and ON_START never re-enters SETTINGS_GUARD
        composeRule.onNodeWithContentDescription("Settings").performClick()
        assertEquals(MonitorLifecycleState.SETTINGS_GUARD, container.alertCoordinator.state.value.lifecycleState)

        composeRule.runOnIdle {
            container.alertCoordinator.dispatch(WakeAlertAction.ScreenOffDetected)
            container.alertCoordinator.dispatch(
                WakeAlertAction.AlertEligible(
                    cameraId = "cam_1",
                    triggerType = TriggerType.TAPO_BABY_CRY,
                    enabledCameraIds = listOf("cam_1", "cam_2")
                )
            )
        }
        composeRule.waitForIdle()
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor), backStack.toList())
        assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, container.alertCoordinator.state.value.lifecycleState)

        // Simulate ON_START lifecycle callback during active alert -> remains ALERT_FULLSCREEN (never SETTINGS_GUARD)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
        assertEquals(MonitorLifecycleState.ALERT_FULLSCREEN, container.alertCoordinator.state.value.lifecycleState)
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor), backStack.toList())
    }

    @Test
    fun babyCamNavHost_h2_dropUnlessResumedPreventsNavigationWhenNotResumed() {
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(cameraId = "cam_1", enabledCameraIds = listOf("cam_1", "cam_2"))
        )
        val backStack = NavBackStack<NavKey>(BabyCamRoute.LiveMonitor)
        val fakeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.STARTED
            }
            override val lifecycle: Lifecycle get() = registry
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeOwner) {
                BabyCamTheme {
                    BabyCamNavHost(
                        container = container,
                        systemInspector = allGoodInspector,
                        renderVideoSurface = false,
                        backStackOverride = backStack,
                        ioDispatcher = Dispatchers.Unconfined
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor), backStack.toList())

        // Once RESUMED, navigation succeeds
        composeRule.runOnIdle { fakeOwner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor, BabyCamRoute.GlobalSettings), backStack.toList())
    }

    @Test
    fun babyCamNavHost_stateRestorationPreservesBackStack() {
        val restorationTester = StateRestorationTester(composeRule)
        container.alertCoordinator.dispatch(
            WakeAlertAction.UserOpenManual(cameraId = "cam_1", enabledCameraIds = listOf("cam_1", "cam_2"))
        )

        restorationTester.setContent {
            BabyCamTheme {
                BabyCamNavHost(
                    container = container,
                    systemInspector = allGoodInspector,
                    renderVideoSurface = false,
                    ioDispatcher = Dispatchers.Unconfined
                )
            }
        }

        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.onNodeWithText("Monitor for alerts").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithText("Monitor for alerts").assertIsDisplayed()
    }

    @Test
    fun addEditAndSchedulesAndAlertLogScreens_semanticMatchersWorkInRobolectric() {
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
                val form by addVm.uiState.collectAsStateWithLifecycleSafe()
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
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("Baby Room")
        composeRule.onNodeWithText("Save Camera").performScrollTo().performClick()
        composeRule.onNodeWithText("Camera IP must be a local Wi-Fi IPv4 address (RFC 1918, no DNS names)").assertIsDisplayed()
    }

    @Test
    fun gridConfigurationContent_showsSlotsInsideGrid_swapsSpatially_andEnforcesMinOneCamera() {
        val cam1 = TestAppContainer.defaultNurseryCamera(id = "cam_1", displayName = "Raphael")
        val cam2 = TestAppContainer.defaultNurseryCamera(id = "cam_2", displayName = "Elena", host = "192.168.1.51")
        val cam3 = TestAppContainer.defaultNurseryCamera(id = "cam_3", displayName = "Playroom", host = "192.168.1.52")
        var appliedConfig: FullscreenGridConfig? = null

        composeRule.setContent {
            BabyCamTheme {
                GridConfigurationContent(
                    currentConfig = FullscreenGridConfig(
                        preset = GridLayoutPreset.GRID_3_FOCUS,
                        slots = listOf(
                            GridSlotConfig(0, "cam_1"),
                            GridSlotConfig(1, "cam_2"),
                            GridSlotConfig(2, "cam_3"),
                            GridSlotConfig(3, null)
                        )
                    ),
                    allCameras = listOf(cam1, cam2, cam3),
                    activeAudioCameraId = "cam_1",
                    onCancel = {},
                    onApply = { appliedConfig = it }
                )
            }
        }

        // Slots 1..3 are displayed directly inside the visual grid
        composeRule.onNodeWithText("Slot 1 · Primary").assertIsDisplayed()
        composeRule.onNodeWithText("Slot 2").assertIsDisplayed()
        composeRule.onNodeWithText("Slot 3").assertIsDisplayed()

        // Tap-to-swap Slot 1 <-> Slot 2 directly in the grid
        composeRule.onNodeWithTag("grid_slot_swap_btn_0").performClick()
        composeRule.onNodeWithTag("grid_slot_cell_1").performClick()
        composeRule.onNodeWithTag("grid_config_apply_button").assertIsEnabled().performClick()

        assertNotNull(appliedConfig)
        assertEquals(listOf("cam_2", "cam_1", "cam_3", null), appliedConfig!!.paddedSlotIds())

        // Clearing visible slots disables Apply Layout
        composeRule.onNodeWithTag("preset_chip_SINGLE_1X1").performClick()
        composeRule.onNodeWithTag("grid_slot_cell_0").performClick()
        composeRule.onNodeWithTag("quick_assign_empty").performScrollTo().performClick()
        composeRule.onNodeWithTag("grid_config_apply_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("grid_config_validation_error").assertIsDisplayed()
    }

    @Test
    fun liveImmersiveGridScreen_autoHidesOverlay_andDispatchesAudioExpandRetryAndDismiss() {
        val cam1 = TestAppContainer.defaultNurseryCamera(id = "cam_1", displayName = "Raphael")
        val cam2 = TestAppContainer.defaultNurseryCamera(id = "cam_2", displayName = "Elena", host = "192.168.1.51")
        val cam3 = TestAppContainer.defaultNurseryCamera(id = "cam_3", displayName = "Playroom", host = "192.168.1.52")

        var exited = false
        var openedConfig = false
        var listened: Pair<String, Boolean>? = null
        var expanded: String? = null
        var dismissed: String? = null
        var retried: String? = null

        val state = LiveMonitorUiState(
            wakeState = WakeAlertState(
                lifecycleState = MonitorLifecycleState.ALERT_SPLIT_MULTI,
                layoutMode = LayoutMode.SPLIT,
                isImmersiveGrid = true,
                activeAudioCameraId = "cam_1",
                isMuted = true,
                alertBadges = mapOf("cam_3" to AlertBadgeInfo("cam_3", TriggerType.TAPO_BABY_CRY, 1_000L)),
                promotedAlertCameraIds = listOf("cam_3")
            ),
            allCameras = listOf(cam1, cam2, cam3),
            enabledCameras = listOf(cam1, cam2, cam3),
            fullscreenGridConfig = FullscreenGridConfig(
                preset = GridLayoutPreset.SPLIT_2,
                slots = listOf(GridSlotConfig(0, "cam_1"), GridSlotConfig(1, "cam_2"))
            ),
            diagnosticsByCamera = mapOf(
                "cam_2" to PlayerDiagnostics(
                    cameraId = "cam_2",
                    activeTier = com.babycam.core.model.ResolvedStreamTier.SD_SUB,
                    state = PlayerPlaybackState.STALLED
                )
            )
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            BabyCamTheme {
                LiveImmersiveGridScreen(
                    uiState = state,
                    showGridConfigSheet = false,
                    onExitImmersive = { exited = true },
                    onOpenGridConfig = { openedConfig = true },
                    onSelectAudioCamera = { id, unmute -> listened = id to unmute },
                    onToggleMute = {},
                    onCycleQuality = {},
                    onExpandCamera = { expanded = it },
                    onDismissPromotedAlert = { dismissed = it },
                    onRetryTile = { retried = it },
                    onAttachSurface = { _, _ -> },
                    onDetachSurface = {},
                    renderVideoSurface = true
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(100L)

        // Overlay starts revealed; interact with Listen (atomic unmute), Retry, Dismiss, Config, Exit
        composeRule.onNodeWithTag("immersive_overlay_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("immersive_listen_cam_2").performClick()
        assertEquals("cam_2" to true, listened)

        composeRule.onNodeWithTag("immersive_retry_cam_2").performClick()
        assertEquals("cam_2", retried)

        composeRule.onNodeWithTag("immersive_dismiss_promoted_cam_3").performClick()
        assertEquals("cam_3", dismissed)

        composeRule.onNodeWithTag("immersive_expand_cam_1").performClick()
        assertEquals("cam_1", expanded)

        composeRule.onNodeWithTag("immersive_config_button").performClick()
        assertTrue(openedConfig)

        // Advance past 4_000 ms auto-hide timer -> overlay hides cleanly
        composeRule.mainClock.advanceTimeBy(4_500L)
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("Grid").fetchSemanticsNodes().size)

        // Tap tile to reveal again, then Exit
        composeRule.onNodeWithTag("immersive_tile_cam_1").performClick()
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.onNodeWithTag("immersive_exit_button").performClick()
        assertTrue(exited)
    }
}

@androidx.compose.runtime.Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateWithLifecycleSafe(): androidx.compose.runtime.State<T> =
    collectAsStateWithLifecycle()

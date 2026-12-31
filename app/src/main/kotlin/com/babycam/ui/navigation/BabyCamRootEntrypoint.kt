/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.navigation

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.di.AppContainer
import com.babycam.service.BabyCamMonitorService
import com.babycam.ui.screens.AddEditCameraScreen
import com.babycam.ui.screens.AlertLogScreen
import com.babycam.ui.screens.CameraListScreen
import com.babycam.ui.screens.EmptyMonitorScreen
import com.babycam.ui.screens.GlobalSettingsScreen
import com.babycam.ui.screens.GridConfigurationSheet
import com.babycam.ui.screens.ImmersiveSystemBarsEffect
import com.babycam.ui.screens.LiveFullScreen
import com.babycam.ui.screens.LiveImmersiveGridScreen
import com.babycam.ui.screens.LiveSplitScreen
import com.babycam.ui.screens.SchedulesScreen
import com.babycam.ui.screens.SetupChecklistScreen
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.viewmodels.AddEditCameraViewModel
import com.babycam.ui.viewmodels.AlertLogViewModel
import com.babycam.ui.viewmodels.AndroidSetupSystemInspector
import com.babycam.ui.viewmodels.CameraListViewModel
import com.babycam.ui.viewmodels.GlobalSettingsViewModel
import com.babycam.ui.viewmodels.LiveMonitorViewModel
import com.babycam.ui.viewmodels.SchedulesViewModel
import com.babycam.ui.viewmodels.SetupChecklistViewModel
import com.babycam.ui.viewmodels.SetupExternalTarget
import com.babycam.ui.viewmodels.SetupSystemInspector
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun interface BabyCamRootEntrypoint {
    @Composable
    fun Content(container: AppContainer)
}

object PlaceholderBabyCamRootEntrypoint : BabyCamRootEntrypoint {
    @Composable
    override fun Content(container: AppContainer) {
        BabyCamTheme(darkTheme = true) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                BabyCamNavHost(container = container)
            }
        }
    }
}

@Composable
fun BabyCamNavHost(
    container: AppContainer,
    systemInspector: SetupSystemInspector = rememberSystemInspector(),
    renderVideoSurface: Boolean = true,
    onLaunchExternalIntent: ((Context, SetupExternalTarget) -> Unit)? = null,
    backStackOverride: NavBackStack<NavKey>? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    val context = LocalContext.current.applicationContext
    val alertState by container.alertCoordinator.state.collectAsStateWithLifecycle()
    val cameras by container.cameraRepository.cameras.collectAsStateWithLifecycle(initialValue = emptyList())

    // C1 + ANR #3: Compute initial routes synchronously from in-memory FSM state (zero Binder IPC on Main),
    // then call rememberNavBackStack at a single unconditional call site.
    val initialLifecycle = remember { container.alertCoordinator.state.value.lifecycleState }
    val initialRoutes = remember(initialLifecycle) {
        if (initialLifecycle == MonitorLifecycleState.SETTINGS_GUARD) {
            arrayOf<NavKey>(BabyCamRoute.LiveMonitor, BabyCamRoute.SetupChecklist)
        } else {
            arrayOf<NavKey>(BabyCamRoute.LiveMonitor)
        }
    }
    val backStack = backStackOverride ?: rememberNavBackStack(*initialRoutes)

    // ANR #3: Check DB & system permissions off the main thread on initial launch.
    LaunchedEffect(Unit) {
        val currentLifecycle = container.alertCoordinator.state.value.lifecycleState
        val isAlertNow = currentLifecycle == MonitorLifecycleState.ALERT_FULLSCREEN ||
            currentLifecycle == MonitorLifecycleState.ALERT_SPLIT_MULTI
        if (!isAlertNow) {
            val needsSetup = withContext(ioDispatcher) {
                val existingCameras = runCatching { container.cameraRepository.getAll() }.getOrDefault(emptyList())
                val noEnabledCameras = existingCameras.none { it.enabled }
                noEnabledCameras || systemInspector.hasMissingCriticalPermissions()
            }
            if (needsSetup &&
                container.alertCoordinator.state.value.lifecycleState != MonitorLifecycleState.ALERT_FULLSCREEN &&
                container.alertCoordinator.state.value.lifecycleState != MonitorLifecycleState.ALERT_SPLIT_MULTI
            ) {
                if (backStack.lastOrNull() == BabyCamRoute.LiveMonitor) {
                    backStack.add(BabyCamRoute.SetupChecklist)
                }
                container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
            }
        }
    }

    // C2: React to FSM lifecycleState changes — alert wake ALWAYS clears Settings back to LiveMonitor.
    LaunchedEffect(alertState.lifecycleState) {
        when (alertState.lifecycleState) {
            MonitorLifecycleState.ALERT_FULLSCREEN,
            MonitorLifecycleState.ALERT_SPLIT_MULTI -> {
                resetBackStackToLiveMonitor(backStack)
            }
            MonitorLifecycleState.SETTINGS_GUARD -> {
                if (backStack.lastOrNull() == BabyCamRoute.LiveMonitor) {
                    backStack.add(BabyCamRoute.SetupChecklist)
                }
            }
            else -> Unit
        }
    }

    // Clear stale Settings routes back to [LiveMonitor] on alert wake intents
    LaunchedEffect(container.alertCoordinator) {
        container.alertCoordinator.clearSettingsBackStackEvents.collect {
            resetBackStackToLiveMonitor(backStack)
        }
    }

    // C2: On ON_START (e.g. returning from external OS settings), never re-enter SETTINGS_GUARD if an alert is active.
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        val currentLifecycle = container.alertCoordinator.state.value.lifecycleState
        if (currentLifecycle == MonitorLifecycleState.ALERT_FULLSCREEN ||
            currentLifecycle == MonitorLifecycleState.ALERT_SPLIT_MULTI
        ) {
            resetBackStackToLiveMonitor(backStack)
        } else {
            val top = backStack.lastOrNull()
            if (top != null && top != BabyCamRoute.LiveMonitor &&
                currentLifecycle != MonitorLifecycleState.SETTINGS_GUARD
            ) {
                container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
            }
        }
    }

    fun navigateToSettings(route: BabyCamRoute) {
        if (route == BabyCamRoute.LiveMonitor) return
        if (backStack.lastOrNull() != route) {
            backStack.add(route)
        }
        container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
    }

    fun popBack() {
        if (backStack.size > 1) {
            val popped = backStack.removeLastOrNull()
            if (backStack.lastOrNull() == BabyCamRoute.LiveMonitor) {
                // H4 & M3: Delegate directly to AlertCoordinator.exitSettings() so latest cameras/prefs are authoritative
                val wasOnAlertLog = popped == BabyCamRoute.AlertLog
                container.alertCoordinator.exitSettings(
                    requestedCameraId = null,
                    preserveManualCallerLayout = wasOnAlertLog
                )
            }
        }
    }

    fun exitSettingsToCamera(cameraId: String) {
        resetBackStackToLiveMonitor(backStack)
        // H4: Use AlertCoordinator.exitSettings(requestedCameraId = cameraId)
        container.alertCoordinator.exitSettings(
            requestedCameraId = cameraId,
            preserveManualCallerLayout = false
        )
    }

    NavDisplay(
        backStack = backStack,
        onBack = { popBack() },
        transitionSpec = {
            (slideInHorizontally(initialOffsetX = { it / 4 }, animationSpec = tween(220)) +
                fadeIn(animationSpec = tween(220))) togetherWith
                (slideOutHorizontally(targetOffsetX = { -it / 4 }, animationSpec = tween(220)) +
                    fadeOut(animationSpec = tween(180)))
        },
        popTransitionSpec = {
            (slideInHorizontally(initialOffsetX = { -it / 4 }, animationSpec = tween(220)) +
                fadeIn(animationSpec = tween(220))) togetherWith
                (slideOutHorizontally(targetOffsetX = { it / 4 }, animationSpec = tween(220)) +
                    fadeOut(animationSpec = tween(180)))
        },
        predictivePopTransitionSpec = {
            (slideInHorizontally(initialOffsetX = { -it / 4 }, animationSpec = tween(220)) +
                fadeIn(animationSpec = tween(220))) togetherWith
                (slideOutHorizontally(targetOffsetX = { it / 4 }, animationSpec = tween(220)) +
                    fadeOut(animationSpec = tween(180)))
        },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator()
        ),
        entryProvider = entryProvider {
            entry<BabyCamRoute.LiveMonitor> {
                val liveViewModel: LiveMonitorViewModel = viewModel(
                    factory = LiveMonitorViewModel.Factory(
                        alertCoordinator = container.alertCoordinator,
                        cameraRepository = container.cameraRepository,
                        userPreferencesRepository = container.userPreferencesRepository,
                        rtspStreamManager = container.rtspStreamManager,
                        mediaCaptureManager = container.mediaCaptureManager,
                        ptzController = container.ptzController,
                        monotonicClock = container.monotonicClock
                    )
                )
                val uiState by liveViewModel.uiState.collectAsStateWithLifecycle()
                var showGridConfigSheet by rememberSaveable { mutableStateOf(false) }

                LaunchedEffect(uiState.wakeState.lifecycleState) {
                    if (uiState.wakeState.lifecycleState == MonitorLifecycleState.SETTINGS_GUARD ||
                        uiState.wakeState.lifecycleState == MonitorLifecycleState.IDLE_SCREEN_OFF
                    ) {
                        showGridConfigSheet = false
                    }
                }

                val isImmersiveActive = uiState.wakeState.isImmersiveGrid &&
                    uiState.wakeState.shouldStream &&
                    uiState.enabledCameras.isNotEmpty()

                ImmersiveSystemBarsEffect(immersive = isImmersiveActive && !showGridConfigSheet)

                BackHandler(enabled = isImmersiveActive && !showGridConfigSheet) {
                    liveViewModel.exitImmersiveGrid()
                }

                val openChecklist = dropUnlessResumed { navigateToSettings(BabyCamRoute.SetupChecklist) }
                val openAddCamera = dropUnlessResumed { navigateToSettings(BabyCamRoute.AddEditCamera(null)) }
                val openAlertLog = dropUnlessResumed { navigateToSettings(BabyCamRoute.AlertLog) }
                val openGlobalSettings = dropUnlessResumed { navigateToSettings(BabyCamRoute.GlobalSettings) }

                if (isImmersiveActive) {
                    LiveImmersiveGridScreen(
                        uiState = uiState,
                        showGridConfigSheet = showGridConfigSheet,
                        onExitImmersive = liveViewModel::exitImmersiveGrid,
                        onOpenGridConfig = { showGridConfigSheet = true },
                        onSelectAudioCamera = liveViewModel::selectAudioCamera,
                        onToggleMute = liveViewModel::toggleMute,
                        onCycleQuality = liveViewModel::cycleQualityOverride,
                        onExpandCamera = liveViewModel::selectCameraFullscreen,
                        onDismissPromotedAlert = liveViewModel::dismissPromotedAlert,
                        onRetryTile = liveViewModel::retryTile,
                        onAttachSurface = liveViewModel::attachSurface,
                        onDetachSurface = { camId -> liveViewModel.detachSurface(camId) },
                        onDetachSurfaceHandle = { camId, tv -> liveViewModel.detachSurface(camId, tv) },
                        renderVideoSurface = renderVideoSurface
                    )
                } else {
                    when (uiState.wakeState.layoutMode) {
                        LayoutMode.EMPTY -> {
                            EmptyMonitorScreen(
                                onOpenSetupChecklist = openChecklist,
                                onAddCamera = openAddCamera,
                                onNavigateLog = openAlertLog,
                                onNavigateSettings = openGlobalSettings
                            )
                        }
                        LayoutMode.FULLSCREEN -> {
                            val focused = uiState.enabledCameras.firstOrNull {
                                it.id == uiState.wakeState.focusedCameraId
                            } ?: uiState.enabledCameras.firstOrNull()

                            if (focused == null) {
                                EmptyMonitorScreen(
                                    onOpenSetupChecklist = openChecklist,
                                    onAddCamera = openAddCamera,
                                    onNavigateLog = openAlertLog,
                                    onNavigateSettings = openGlobalSettings
                                )
                            } else {
                                LiveFullScreen(
                                    uiState = uiState,
                                    camera = focused,
                                    onToggleSplitView = liveViewModel::toggleSplitView,
                                    onSelectCameraFullscreen = liveViewModel::selectCameraFullscreen,
                                    onToggleMute = liveViewModel::toggleMute,
                                    onCycleQuality = liveViewModel::cycleQualityOverride,
                                    onRetryTile = liveViewModel::retryTile,
                                    onAttachSurface = liveViewModel::attachSurface,
                                    onDetachSurface = { camId -> liveViewModel.detachSurface(camId) },
                                    onDetachSurfaceHandle = { camId, tv -> liveViewModel.detachSurface(camId, tv) },
                                    onCaptureSnapshot = liveViewModel::captureSnapshot,
                                    onToggleRecording = liveViewModel::toggleRecording,
                                    onJoystickMove = liveViewModel::onJoystickMove,
                                    onPtzStop = liveViewModel::onPtzStop,
                                    onNavigateLog = openAlertLog,
                                    onNavigateSettings = openGlobalSettings,
                                    onDismissMessage = liveViewModel::clearStatusMessage,
                                    onEnterImmersiveGrid = liveViewModel::enterImmersiveGrid,
                                    renderVideoSurface = renderVideoSurface
                                )
                            }
                        }
                        LayoutMode.SPLIT -> {
                            if (uiState.splitOrderedCameras.isEmpty()) {
                                Box(Modifier.fillMaxSize())
                            } else {
                                LiveSplitScreen(
                                    uiState = uiState,
                                    onSelectCameraFullscreen = liveViewModel::selectCameraFullscreen,
                                    onSelectAudioCamera = { camId -> liveViewModel.selectAudioCamera(camId) },
                                    onToggleMute = liveViewModel::toggleMute,
                                    onCycleQuality = liveViewModel::cycleQualityOverride,
                                    onRetryTile = liveViewModel::retryTile,
                                    onAttachSurface = liveViewModel::attachSurface,
                                    onDetachSurface = { camId -> liveViewModel.detachSurface(camId) },
                                    onDetachSurfaceHandle = { camId, tv -> liveViewModel.detachSurface(camId, tv) },
                                    onVisibleCameraIdsChanged = liveViewModel::updateVisibleSplitCameraIds,
                                    onNavigateLog = openAlertLog,
                                    onNavigateSettings = openGlobalSettings,
                                    onEnterImmersiveGrid = liveViewModel::enterImmersiveGrid,
                                    onOpenGridConfig = { showGridConfigSheet = true },
                                    renderVideoSurface = renderVideoSurface
                                )
                            }
                        }
                    }
                }

                if (showGridConfigSheet) {
                    GridConfigurationSheet(
                        currentConfig = uiState.fullscreenGridConfig,
                        allCameras = uiState.allCameras,
                        activeAudioCameraId = uiState.wakeState.activeAudioCameraId,
                        onDismiss = { showGridConfigSheet = false },
                        onApply = { newConfig ->
                            liveViewModel.applyFullscreenGridConfig(newConfig)
                            showGridConfigSheet = false
                        }
                    )
                }
            }

            entry<BabyCamRoute.SetupChecklist> {
                val checklistVm: SetupChecklistViewModel = viewModel(
                    factory = SetupChecklistViewModel.Factory(
                        alertCoordinator = container.alertCoordinator,
                        cameraRepository = container.cameraRepository,
                        systemInspector = systemInspector,
                        ioDispatcher = ioDispatcher
                    )
                )
                val checklistState by checklistVm.uiState.collectAsStateWithLifecycle()
                SetupChecklistScreen(
                    uiState = checklistState,
                    hasCameras = cameras.isNotEmpty(),
                    onBack = dropUnlessResumed { popBack() },
                    onRefreshChecks = checklistVm::refreshChecks,
                    onExternalSettingsClick = checklistVm::onExternalSettingsLaunch,
                    onDismissPixel3Tip = checklistVm::dismissPixel3Tip,
                    onNavigateCameras = dropUnlessResumed { navigateToSettings(BabyCamRoute.CameraList) },
                    onNavigateAddCamera = dropUnlessResumed { navigateToSettings(BabyCamRoute.AddEditCamera(null)) },
                    onNavigateEditCamera = dropUnlessResumedArg { camId ->
                        navigateToSettings(BabyCamRoute.AddEditCamera(camId))
                    },
                    onSetShowNotificationRationale = checklistVm::setShowNotificationRationale,
                    onMarkNotificationPermissionAttempted = checklistVm::markNotificationPermissionAttempted,
                    onLaunchExternalIntent = onLaunchExternalIntent
                )
            }

            entry<BabyCamRoute.CameraList> {
                val listVm: CameraListViewModel = viewModel(
                    factory = CameraListViewModel.Factory(
                        cameraRepository = container.cameraRepository,
                        scheduleRepository = container.scheduleRepository,
                        alertCoordinator = container.alertCoordinator,
                        monotonicClock = container.monotonicClock
                    )
                )
                val listState by listVm.uiState.collectAsStateWithLifecycle()
                CameraListScreen(
                    uiState = listState,
                    onBack = dropUnlessResumed { popBack() },
                    onToggleEnabled = listVm::setCameraEnabled,
                    onAddCamera = dropUnlessResumed { navigateToSettings(BabyCamRoute.AddEditCamera(null)) },
                    onEditCamera = dropUnlessResumedArg { camId ->
                        navigateToSettings(BabyCamRoute.AddEditCamera(camId))
                    },
                    onOpenSchedules = dropUnlessResumedArg { camId ->
                        navigateToSettings(BabyCamRoute.Schedules(camId))
                    },
                    onViewCamera = dropUnlessResumedArg { camId ->
                        exitSettingsToCamera(camId)
                    },
                    onDeleteCamera = listVm::deleteCamera
                )
            }

            entry<BabyCamRoute.AddEditCamera> { key ->
                val addEditVm: AddEditCameraViewModel = viewModel(
                    factory = AddEditCameraViewModel.Factory(
                        editCameraId = key.cameraId,
                        cameraRepository = container.cameraRepository,
                        credentialVault = container.credentialVault,
                        onvifDiscoveryClient = container.onvifDiscoveryClient,
                        onvifMediaPtzClient = container.onvifMediaPtzClient,
                        lanPolicy = container.lanPolicy
                    )
                )
                val formState by addEditVm.uiState.collectAsStateWithLifecycle()
                AddEditCameraScreen(
                    uiState = formState,
                    onBack = dropUnlessResumed { popBack() },
                    onSaved = dropUnlessResumed { popBack() },
                    onScanLan = addEditVm::scanLan,
                    onSelectDiscovered = addEditVm::applyDiscoveredCamera,
                    onDisplayNameChange = addEditVm::updateDisplayName,
                    onHostChange = addEditVm::updateHost,
                    onPortChange = addEditVm::updatePort,
                    onPortPreset = addEditVm::selectPortPreset,
                    onUsernameChange = addEditVm::updateUsername,
                    onPasswordChange = addEditVm::updatePassword,
                    onTestOnvif = addEditVm::testOnvifAndFetchProfiles,
                    onTapoNameChange = addEditVm::updateTapoCameraName,
                    onTapoAliasesChange = addEditVm::updateTapoAliases,
                    onMainUriChange = addEditVm::updateMainStreamUri,
                    onSubUriChange = addEditVm::updateSubStreamUri,
                    onCryKeywordsChange = addEditVm::updateCryKeywords,
                    onNegativeKeywordsChange = addEditVm::updateNegativeKeywords,
                    onToggleAdvanced = addEditVm::toggleAdvancedExpanded,
                    onSave = addEditVm::save
                )
            }

            entry<BabyCamRoute.Schedules> { key ->
                val schedVm: SchedulesViewModel = viewModel(
                    factory = SchedulesViewModel.Factory(
                        initialCameraId = key.cameraId,
                        cameraRepository = container.cameraRepository,
                        scheduleRepository = container.scheduleRepository,
                        scheduleEvaluator = container.scheduleEvaluator,
                        clockProvider = container.clockProvider
                    )
                )
                val schedState by schedVm.uiState.collectAsStateWithLifecycle()
                SchedulesScreen(
                    uiState = schedState,
                    onBack = dropUnlessResumed { popBack() },
                    onSelectCamera = schedVm::selectCamera,
                    onToggleSchedule = schedVm::toggleScheduleEnabled,
                    onOpenNewSchedule = schedVm::openNewSchedule,
                    onOpenEditSchedule = schedVm::openEditSchedule,
                    onOpenScheduleById = schedVm::openScheduleById,
                    onDismissEditor = schedVm::dismissEditor,
                    onUpdateDraft = schedVm::updateDraft,
                    onSaveDraft = schedVm::saveDraft,
                    onDeleteSchedule = schedVm::deleteSchedule,
                    onNavigateAddCamera = dropUnlessResumed { navigateToSettings(BabyCamRoute.AddEditCamera(null)) }
                )
            }

            entry<BabyCamRoute.AlertLog> {
                val logVm: AlertLogViewModel = viewModel(
                    factory = AlertLogViewModel.Factory(
                        alertLogRepository = container.alertLogRepository,
                        cameraRepository = container.cameraRepository,
                        tapoNotificationMatcher = container.tapoNotificationMatcher
                    )
                )
                val logState by logVm.uiState.collectAsStateWithLifecycle()
                AlertLogScreen(
                    uiState = logState,
                    onBack = dropUnlessResumed { popBack() },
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

            entry<BabyCamRoute.GlobalSettings> {
                val settingsVm: GlobalSettingsViewModel = viewModel(
                    factory = GlobalSettingsViewModel.Factory(
                        userPreferencesRepository = container.userPreferencesRepository,
                        cameraRepository = container.cameraRepository,
                        configBackupManager = container.configBackupManager,
                        alertCoordinator = container.alertCoordinator,
                        systemInspector = systemInspector,
                        onMonitoringToggled = { enabled ->
                            val serviceIntent = Intent(context, BabyCamMonitorService::class.java)
                            if (enabled) {
                                runCatching { context.startForegroundService(serviceIntent) }
                            } else {
                                runCatching { context.stopService(serviceIntent) }
                            }
                        },
                        ioDispatcher = ioDispatcher
                    )
                )
                val settingsState by settingsVm.uiState.collectAsStateWithLifecycle()
                GlobalSettingsScreen(
                    uiState = settingsState,
                    onBack = dropUnlessResumed { popBack() },
                    onNavigateChecklist = dropUnlessResumed { navigateToSettings(BabyCamRoute.SetupChecklist) },
                    onNavigateCameras = dropUnlessResumed { navigateToSettings(BabyCamRoute.CameraList) },
                    onNavigateSchedules = dropUnlessResumed { navigateToSettings(BabyCamRoute.Schedules(null)) },
                    onNavigateAlertLog = dropUnlessResumed { navigateToSettings(BabyCamRoute.AlertLog) },
                    onRefreshTimeout = settingsVm::refreshTimeoutLabel,
                    onExternalSettingsLaunch = settingsVm::onExternalSettingsLaunch,
                    onMonitoringChanged = settingsVm::setMonitoringEnabled,
                    onDefaultSplitAudioChanged = settingsVm::setDefaultSplitAudioCamera,
                    onDebounceChanged = settingsVm::setTriggerDebounceSeconds,
                    onTapoPackageChanged = settingsVm::setTapoPackageName,
                    onHoldWakeLockChanged = settingsVm::setHoldCpuWakeLock,
                    onLogGroupedTapoChanged = settingsVm::setLogIgnoredTapoSummaries,
                    onIncludePasswordsChanged = settingsVm::setIncludeEncryptedPasswords,
                    onToggleAdvanced = settingsVm::toggleAdvancedExpanded,
                    onRequestExportPassphraseDialog = settingsVm::requestExportPassphraseDialog,
                    onUpdateExportPassphrase = settingsVm::updateExportPassphrase,
                    onExportToUri = settingsVm::exportToUri,
                    onImportUri = settingsVm::importFromUri,
                    onUpdateImportPassphrase = settingsVm::updateImportPassphrase,
                    onSubmitImportPassphrase = settingsVm::submitImportPassphrase,
                    onApplyImport = settingsVm::applyImport,
                    onDismissImportDialogs = settingsVm::dismissImportDialogs,
                    onDismissStatusMessage = settingsVm::clearStatusMessage
                )
            }
        }
    )
}

@Composable
private fun <T> dropUnlessResumedArg(block: (T) -> Unit): (T) -> Unit {
    val lifecycleOwner = LocalLifecycleOwner.current
    return { arg ->
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            block(arg)
        }
    }
}

@Composable
private fun rememberSystemInspector(): SetupSystemInspector {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidSetupSystemInspector(context) }
}

internal fun resetBackStackToLiveMonitor(backStack: NavBackStack<NavKey>) {
    while (backStack.size > 1) {
        backStack.removeLastOrNull()
    }
    if (backStack.isEmpty()) {
        backStack.add(BabyCamRoute.LiveMonitor)
    } else if (backStack.first() != BabyCamRoute.LiveMonitor) {
        backStack.clear()
        backStack.add(BabyCamRoute.LiveMonitor)
    }
}

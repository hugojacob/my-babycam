/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.coordinator

import com.babycam.core.alerts.FullscreenGridResolver
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.ScheduleEvaluator
import com.babycam.core.alerts.TapoMatchResult
import com.babycam.core.alerts.TapoNotificationMatcher
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.alerts.WakeAlertState
import com.babycam.core.alerts.WakeAlertStateMachine
import com.babycam.core.alerts.WakeSideEffect
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertLogRepository
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.AlertTriggerEvent
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.CredentialVault
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.RawTapoNotification
import com.babycam.core.model.ScheduleRepository
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import com.babycam.core.model.UserPreferencesRepository
import com.babycam.core.onvif.PullPointHealth
import com.babycam.core.streaming.impl.MediaCaptureManager
import com.babycam.core.streaming.impl.RtspStreamManager
import com.babycam.wake.DisplayMonitor
import com.babycam.wake.WakeLauncher
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/**
 * Process-scoped `@Singleton` coordinator in [applicationScope] acting as the single source of truth
 * for Tapo & ONVIF alert evaluation, debounce, state transitions, stream lifecycle, and ordered
 * screen-off / settings-guard teardown (surviving `BabyCamMonitorService` restarts).
 */
class AlertCoordinator(
    private val applicationScope: CoroutineScope,
    private val cameraRepository: CameraRepository,
    private val scheduleRepository: ScheduleRepository,
    private val alertLogRepository: AlertLogRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val credentialVault: CredentialVault,
    private val scheduleEvaluator: ScheduleEvaluator,
    private val tapoNotificationMatcher: TapoNotificationMatcher,
    private val wakeAlertStateMachine: WakeAlertStateMachine,
    private val rtspStreamManager: RtspStreamManager,
    private val mediaCaptureManager: MediaCaptureManager,
    private val ptzController: PtzController,
    private val wakeLauncher: WakeLauncher,
    private val displayMonitor: DisplayMonitor,
    private val clockProvider: ClockProvider,
    private val monotonicClock: MonotonicClock,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val externalSettingsTtlMs: Long = WakeAlertStateMachine.EXTERNAL_SETTINGS_TTL_MS
) {
    val state: StateFlow<WakeAlertState> = wakeAlertStateMachine.state

    private val _pullPointHealth = MutableStateFlow<Map<String, PullPointHealth>>(emptyMap())
    val pullPointHealth: StateFlow<Map<String, PullPointHealth>> = _pullPointHealth.asStateFlow()

    private val clearSettingsBackStackChannel = Channel<Unit>(Channel.BUFFERED)
    val clearSettingsBackStackEvents: Flow<Unit> = clearSettingsBackStackChannel.receiveAsFlow()

    private val isActivityStarted = MutableStateFlow(false)
    private val visibleSplitCameraIds = MutableStateFlow<Set<String>?>(null)

    private val finishActivityCallbacks = ConcurrentHashMap<Long, () -> Unit>()
    private val lastAcceptedTriggerElapsedMs = ConcurrentHashMap<Pair<String, TriggerType>, Long>()

    private val teardownMutex = Mutex()
    private val streamReconcileMutex = Mutex()
    private val externalSettingsTimerLock = Any()
    private val promotedExpiryTimerLock = Any()
    private var reconcileJob: Job? = null
    private var externalSettingsTtlJob: Job? = null
    private var promotedExpiryJob: Job? = null

    @Volatile
    private var listenerConnectedWallTimeMs: Long = 0L

    @Volatile
    private var latestCameras: List<CameraConfig> = emptyList()

    @Volatile
    private var latestPreferences: UserPreferences = UserPreferences()

    private sealed interface IncomingEvent {
        data class Tapo(val raw: RawTapoNotification) : IncomingEvent
        data class IgnoredSummary(val raw: RawTapoNotification) : IncomingEvent
        data class Onvif(val event: AlertTriggerEvent) : IncomingEvent
    }

    private val eventChannel = Channel<IncomingEvent>(Channel.UNLIMITED)

    init {
        applicationScope.launch {
            for (incoming in eventChannel) {
                runCatching {
                    when (incoming) {
                        is IncomingEvent.Tapo -> processTapoNotification(incoming.raw)
                        is IncomingEvent.IgnoredSummary -> processIgnoredSummary(incoming.raw)
                        is IncomingEvent.Onvif -> processOnvifMotion(incoming.event)
                    }
                }
            }
        }

        applicationScope.launch {
            combine(
                cameraRepository.cameras,
                userPreferencesRepository.preferences
            ) { cameras, prefs ->
                latestCameras = cameras
                latestPreferences = prefs
                val enabledIds = cameras.filter { it.enabled }.map { it.id }
                enabledIds to prefs.defaultSplitAutoAudioCameraId
            }.collect { (enabledIds, defaultAudioId) ->
                dispatch(
                    WakeAlertAction.CamerasConfigChanged(
                        enabledCameraIds = enabledIds,
                        defaultSplitAutoAudioCameraId = defaultAudioId
                    )
                )
            }
        }

        applicationScope.launch {
            mediaCaptureManager.activeRecordingCameraIds.collect { activeRecordingIds ->
                dispatch(WakeAlertAction.RecordingStateChanged(activeRecordingIds))
            }
        }

        applicationScope.launch {
            val streamSignals = combine(
                wakeAlertStateMachine.state,
                isActivityStarted,
                displayMonitor.isDisplayOn,
                cameraRepository.cameras,
                visibleSplitCameraIds
            ) { machineState, started, displayOn, cameras, splitVisibleOverride ->
                StreamReconcileInputs(
                    machineState = machineState,
                    isActivityStarted = started,
                    isDisplayOn = displayOn,
                    cameras = cameras,
                    splitVisibleOverride = splitVisibleOverride,
                    gridConfig = latestPreferences.fullscreenGridConfig
                )
            }
            combine(streamSignals, userPreferencesRepository.preferences) { inputs, prefs ->
                inputs.copy(gridConfig = prefs.fullscreenGridConfig)
            }.collect { inputs ->
                reconcileStreamsForInputs(inputs)
            }
        }
    }

    fun dispatch(action: WakeAlertAction) {
        when (action) {
            WakeAlertAction.BeginExternalSettingsReturnTtl -> startExternalSettingsTtlTimer()
            WakeAlertAction.ScreenOffDetected,
            is WakeAlertAction.UserExitSettings,
            WakeAlertAction.ExternalSettingsTtlExpired -> cancelExternalSettingsTtlTimer()
            is WakeAlertAction.AlertEligible -> {
                if (wakeAlertStateMachine.state.value.lifecycleState != MonitorLifecycleState.SETTINGS_GUARD) {
                    cancelExternalSettingsTtlTimer()
                }
            }
            else -> Unit
        }
        val result = wakeAlertStateMachine.dispatch(action)
        syncPromotedAlertExpiryTimer(result.newState)
        handleSideEffects(result.sideEffects, result.newState)
    }

    fun exitSettings(
        requestedCameraId: String? = null,
        preserveManualCallerLayout: Boolean = false
    ) {
        val enabledIds = latestCameras.filter { it.enabled }.map { it.id }
        dispatch(
            WakeAlertAction.UserExitSettings(
                enabledCameraIds = enabledIds,
                defaultSplitAutoAudioCameraId = latestPreferences.defaultSplitAutoAudioCameraId,
                requestedCameraId = requestedCameraId,
                preserveManualCallerLayout = preserveManualCallerLayout,
                preferImmersiveOnSplit = latestPreferences.fullscreenGridConfig.preferImmersiveOnSplit
            )
        )
    }

    fun onUserActivity() {
        if (displayMonitor.isDisplayOn.value || state.value.shouldStream) {
            wakeLauncher.pokeScreenTimeout()
        }
    }

    fun onTapoNotification(raw: RawTapoNotification) {
        eventChannel.trySend(IncomingEvent.Tapo(raw))
    }

    fun onIgnoredTapoSummary(raw: RawTapoNotification) {
        eventChannel.trySend(IncomingEvent.IgnoredSummary(raw))
    }

    fun onNotificationRemoved(key: String) {
        tapoNotificationMatcher.onNotificationRemoved(key)
    }

    fun onNotificationListenerConnected(connectedAtWallMs: Long) {
        listenerConnectedWallTimeMs = connectedAtWallMs
    }

    fun onOnvifMotion(event: AlertTriggerEvent) {
        eventChannel.trySend(IncomingEvent.Onvif(event))
    }

    fun updatePullPointHealth(cameraId: String, health: PullPointHealth) {
        _pullPointHealth.update { current -> current + (cameraId to health) }
    }

    fun onScreenOffDetected() {
        dispatch(WakeAlertAction.ScreenOffDetected)
    }

    fun onWakeWatchdogExpired() {
        dispatch(WakeAlertAction.WakeWatchdogExpired)
    }

    fun onActivityVisibleChanged(started: Boolean) {
        isActivityStarted.value = started
        if (started) {
            cancelExternalSettingsTtlTimer()
        }
    }

    fun onActivityFocusChanged(hasWindowFocus: Boolean) {
        wakeLauncher.onActivityFocusChanged(
            hasWindowFocus = hasWindowFocus,
            isDisplayOn = displayMonitor.isDisplayOn.value
        )
        if (!hasWindowFocus) {
            ptzController.onWindowFocusLost()
        }
    }

    fun onAlertWakeIntentReceived() {
        clearSettingsBackStackChannel.trySend(Unit)
    }

    fun updateVisibleSplitCameraIds(visibleIds: Set<String>?) {
        visibleSplitCameraIds.value = visibleIds
    }

    fun registerFinishActivityCallback(sessionId: Long, callback: () -> Unit) {
        finishActivityCallbacks[sessionId] = callback
    }

    fun unregisterFinishActivityCallback(sessionId: Long) {
        finishActivityCallbacks.remove(sessionId)
    }

    private fun startExternalSettingsTtlTimer() {
        synchronized(externalSettingsTimerLock) {
            externalSettingsTtlJob?.cancel()
            externalSettingsTtlJob = applicationScope.launch {
                delay(externalSettingsTtlMs)
                if (!isActivityStarted.value) {
                    dispatch(WakeAlertAction.ExternalSettingsTtlExpired)
                }
            }
        }
    }

    private fun cancelExternalSettingsTtlTimer() {
        synchronized(externalSettingsTimerLock) {
            externalSettingsTtlJob?.cancel()
            externalSettingsTtlJob = null
        }
    }

    private fun syncPromotedAlertExpiryTimer(state: WakeAlertState) {
        synchronized(promotedExpiryTimerLock) {
            promotedExpiryJob?.cancel()
            promotedExpiryJob = null
            if (state.promotedAlertCameraIds.isEmpty() || !state.shouldStream) return

            val nowMono = monotonicClock.elapsedRealtimeMs()
            val nextExpiryDelayMs = state.promotedAlertCameraIds
                .mapNotNull { id -> state.alertBadges[id]?.let { it.lastAlertElapsedMs + WakeAlertStateMachine.BADGE_EXPIRY_MS - nowMono } }
                .minOrNull()
                ?: 0L

            promotedExpiryJob = applicationScope.launch {
                if (nextExpiryDelayMs > 0L) {
                    delay(nextExpiryDelayMs)
                }
                dispatch(WakeAlertAction.PruneExpiredBadges)
            }
        }
    }

    private suspend fun processTapoNotification(raw: RawTapoNotification) {
        val prefs = userPreferencesRepository.current()
        latestPreferences = prefs
        if (!prefs.monitoringEnabled) return

        val cameras = cameraRepository.getAll()
        latestCameras = cameras
        val schedules = scheduleRepository.getAll()

        when (val matchResult = tapoNotificationMatcher.evaluate(raw, cameras, listenerConnectedWallTimeMs)) {
            TapoMatchResult.DuplicateIgnored,
            TapoMatchResult.StaleIgnored -> Unit

            is TapoMatchResult.Unmatched -> {
                appendLog(
                    prefs = prefs,
                    entry = buildLogEntry(
                        triggerType = TriggerType.TAPO_BABY_CRY,
                        cameraId = null,
                        cameraNameSnapshot = null,
                        scheduleId = null,
                        outcome = AlertOutcome.UNMATCHED_TAPO_NOTIFICATION,
                        reasonDetail = matchResult.reason,
                        raw = matchResult.boundedRaw
                    )
                )
            }

            is TapoMatchResult.Matched -> {
                for (matchedCamera in matchResult.matches) {
                    evaluateAndTrigger(
                        camera = matchedCamera.camera,
                        allCameras = cameras,
                        schedules = schedules,
                        triggerType = TriggerType.TAPO_BABY_CRY,
                        prefs = prefs,
                        summary = matchedCamera.matchedRuleDetail,
                        rawNotification = raw
                    )
                }
            }
        }
    }

    private suspend fun processIgnoredSummary(raw: RawTapoNotification) {
        val prefs = userPreferencesRepository.current()
        latestPreferences = prefs
        if (!prefs.logIgnoredTapoSummaries) return
        appendLog(
            prefs = prefs,
            entry = buildLogEntry(
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = null,
                cameraNameSnapshot = null,
                scheduleId = null,
                outcome = AlertOutcome.UNMATCHED_TAPO_NOTIFICATION,
                reasonDetail = "Ignored Tapo group summary notification",
                raw = raw
            )
        )
    }

    private suspend fun processOnvifMotion(event: AlertTriggerEvent) {
        val prefs = userPreferencesRepository.current()
        latestPreferences = prefs
        if (!prefs.monitoringEnabled) return

        val cameras = cameraRepository.getAll()
        latestCameras = cameras
        val camera = cameras.firstOrNull { it.id == event.cameraId } ?: return
        val schedules = scheduleRepository.getAll()

        evaluateAndTrigger(
            camera = camera,
            allCameras = cameras,
            schedules = schedules,
            triggerType = event.triggerType,
            prefs = prefs,
            summary = event.summary,
            rawNotification = event.rawNotification
        )
    }

    private suspend fun evaluateAndTrigger(
        camera: CameraConfig,
        allCameras: List<CameraConfig>,
        schedules: List<CameraSchedule>,
        triggerType: TriggerType,
        prefs: UserPreferences,
        summary: String,
        rawNotification: RawTapoNotification?
    ) {
        if (!camera.enabled) {
            appendLog(
                prefs = prefs,
                entry = buildLogEntry(
                    triggerType = triggerType,
                    cameraId = camera.id,
                    cameraNameSnapshot = camera.displayName,
                    scheduleId = null,
                    outcome = AlertOutcome.SUPPRESSED_CAMERA_DISABLED,
                    reasonDetail = "Camera '${camera.displayName}' is disabled",
                    raw = rawNotification
                )
            )
            return
        }

        val now = clockProvider.now()
        val evalResult = scheduleEvaluator.evaluateForTrigger(
            camera = camera,
            schedules = schedules,
            triggerType = triggerType,
            now = now,
            zoneId = clockProvider.zoneId()
        )
        if (!evalResult.isEligible) {
            appendLog(
                prefs = prefs,
                entry = buildLogEntry(
                    triggerType = triggerType,
                    cameraId = camera.id,
                    cameraNameSnapshot = camera.displayName,
                    scheduleId = null,
                    outcome = AlertOutcome.SUPPRESSED_SCHEDULE_INACTIVE,
                    reasonDetail = "No active schedule matched ${triggerType.name}",
                    raw = rawNotification
                )
            )
            return
        }

        if (wakeAlertStateMachine.state.value.lifecycleState == MonitorLifecycleState.SETTINGS_GUARD) {
            appendLog(
                prefs = prefs,
                entry = buildLogEntry(
                    triggerType = triggerType,
                    cameraId = camera.id,
                    cameraNameSnapshot = camera.displayName,
                    scheduleId = evalResult.matchingScheduleId,
                    outcome = AlertOutcome.SUPPRESSED_SETTINGS_GUARD,
                    reasonDetail = "Suppressed while Settings Guard is active ($summary)",
                    raw = rawNotification
                )
            )
            return
        }

        val nowMono = monotonicClock.elapsedRealtimeMs()
        val debounceKey = camera.id to triggerType
        val debounceMs = prefs.triggerDebounceSeconds.coerceIn(1, 60) * 1_000L
        val lastAccepted = lastAcceptedTriggerElapsedMs[debounceKey]
        if (lastAccepted != null && (nowMono - lastAccepted) < debounceMs) {
            appendLog(
                prefs = prefs,
                entry = buildLogEntry(
                    triggerType = triggerType,
                    cameraId = camera.id,
                    cameraNameSnapshot = camera.displayName,
                    scheduleId = evalResult.matchingScheduleId,
                    outcome = AlertOutcome.SUPPRESSED_DEBOUNCE,
                    reasonDetail = "Debounced within ${prefs.triggerDebounceSeconds}s ($summary)",
                    raw = rawNotification
                )
            )
            return
        }

        val enabledCameras = allCameras
            .filter { it.enabled }
            .sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id })
        val enabledIds = enabledCameras.map { it.id }
        val configuredVisibleGridIds = if (wakeAlertStateMachine.state.value.isImmersiveGrid) {
            FullscreenGridResolver.resolve(
                config = prefs.fullscreenGridConfig,
                enabledCameras = enabledCameras,
                promotedAlertCameraIds = emptyList()
            ).effectiveCameraIds
        } else {
            emptyList()
        }
        val transition = wakeAlertStateMachine.dispatch(
            WakeAlertAction.AlertEligible(
                cameraId = camera.id,
                triggerType = triggerType,
                enabledCameraIds = enabledIds,
                preferImmersiveOnSplit = prefs.fullscreenGridConfig.preferImmersiveOnSplit,
                visibleGridCameraIds = configuredVisibleGridIds
            )
        )
        syncPromotedAlertExpiryTimer(transition.newState)

        val outcome = transition.alertOutcome
        if (outcome != null &&
            outcome != AlertOutcome.SUPPRESSED_SETTINGS_GUARD &&
            outcome != AlertOutcome.SUPPRESSED_CAMERA_DISABLED &&
            outcome != AlertOutcome.SUPPRESSED_DEBOUNCE &&
            outcome != AlertOutcome.SUPPRESSED_SCHEDULE_INACTIVE
        ) {
            lastAcceptedTriggerElapsedMs[debounceKey] = nowMono
            cancelExternalSettingsTtlTimer()
        }

        handleSideEffects(transition.sideEffects, transition.newState)

        appendLog(
            prefs = prefs,
            entry = buildLogEntry(
                triggerType = triggerType,
                cameraId = camera.id,
                cameraNameSnapshot = camera.displayName,
                scheduleId = evalResult.matchingScheduleId,
                outcome = outcome ?: AlertOutcome.WOKE_SCREEN,
                reasonDetail = summary,
                raw = rawNotification
            )
        )
    }

    private fun handleSideEffects(effects: List<WakeSideEffect>, newState: WakeAlertState) {
        for (effect in effects) {
            when (effect) {
                is WakeSideEffect.WakeScreenAndLaunch -> {
                    val cameraName = latestCameras.firstOrNull { it.id == effect.cameraId }?.displayName
                        ?: effect.cameraId
                    wakeLauncher.launchWake(effect.cameraId, cameraName)
                    displayMonitor.startWakeWatchdog()
                }

                WakeSideEffect.PokeScreenTimeout -> {
                    wakeLauncher.pokeScreenTimeout()
                }

                WakeSideEffect.UpdateAudioAndStreams -> {
                    scheduleReconcileCurrent()
                }

                WakeSideEffect.StopStreamsForSettings -> {
                    executeOrderedStopForSettings()
                }

                WakeSideEffect.TeardownStreamsAndFinishActivity -> {
                    executeOrderedTeardownAndFinish(newState.activeSessionId)
                }
            }
        }
    }

    private fun scheduleReconcileCurrent() {
        reconcileJob?.cancel()
        reconcileJob = applicationScope.launch {
            val cameras = cameraRepository.getAll()
            reconcileStreamsForInputs(
                StreamReconcileInputs(
                    machineState = wakeAlertStateMachine.state.value,
                    isActivityStarted = isActivityStarted.value,
                    isDisplayOn = displayMonitor.isDisplayOn.value,
                    cameras = cameras,
                    splitVisibleOverride = visibleSplitCameraIds.value,
                    gridConfig = latestPreferences.fullscreenGridConfig
                )
            )
        }
    }

    private suspend fun reconcileStreamsForInputs(inputs: StreamReconcileInputs) {
        streamReconcileMutex.withLock {
            val machineState = inputs.machineState
            val shouldStreamNow = machineState.shouldStream &&
                inputs.isActivityStarted &&
                inputs.isDisplayOn

            if (!shouldStreamNow) {
                return
            }

            val enabledCameras = inputs.cameras
                .filter { it.enabled }
                .sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id })
            val visibleCameraIds = if (machineState.isImmersiveGrid) {
                FullscreenGridResolver.resolve(
                    config = inputs.gridConfig,
                    enabledCameras = enabledCameras,
                    promotedAlertCameraIds = machineState.promotedAlertCameraIds,
                    alertBadges = machineState.alertBadges,
                    recordingCameraIds = machineState.recordingCameraIds,
                    activeAudioCameraId = machineState.activeAudioCameraId
                ).effectiveCameraIds
            } else {
                when (machineState.layoutMode) {
                    LayoutMode.EMPTY -> emptyList()
                    LayoutMode.FULLSCREEN -> listOfNotNull(machineState.focusedCameraId)
                        .filter { id -> enabledCameras.any { it.id == id } }
                    LayoutMode.SPLIT -> {
                        val orderedIds = enabledCameras.map { it.id }
                        val viewportOverride = inputs.splitVisibleOverride
                        if (viewportOverride != null) {
                            orderedIds.filter { it in viewportOverride || it in machineState.alertBadges }
                        } else {
                            orderedIds
                        }
                    }
                }
            }

            val passwords = LinkedHashMap<String, String>(visibleCameraIds.size)
            for (cameraId in visibleCameraIds) {
                when (val cred = credentialVault.readPassword(cameraId)) {
                    is CredentialReadResult.Found -> passwords[cameraId] = cred.plainPassword
                    CredentialReadResult.Missing -> passwords[cameraId] = ""
                    is CredentialReadResult.Corrupted -> {
                        runCatching { cameraRepository.markRequiresPasswordReentry(cameraId, true) }
                        passwords[cameraId] = ""
                    }
                }
            }

            val currentState = wakeAlertStateMachine.state.value
            if (!currentState.shouldStream || !isActivityStarted.value || !displayMonitor.isDisplayOn.value) {
                return
            }

            val effectiveLayoutIsFullscreen = if (currentState.isImmersiveGrid) {
                visibleCameraIds.size == 1
            } else {
                currentState.layoutMode == LayoutMode.FULLSCREEN
            }
            val effectiveAudioCameraId = if (currentState.isImmersiveGrid) {
                currentState.activeAudioCameraId?.takeIf { it in visibleCameraIds }
                    ?: visibleCameraIds.firstOrNull()
            } else {
                currentState.activeAudioCameraId
            }

            rtspStreamManager.reconcileStreams(
                shouldStream = true,
                visibleCameraIds = visibleCameraIds,
                cameras = enabledCameras,
                passwords = passwords,
                qualityOverrides = currentState.qualityOverrides,
                layoutModeIsFullscreen = effectiveLayoutIsFullscreen,
                activeAudioCameraId = effectiveAudioCameraId,
                isMuted = currentState.isMuted
            )
        }
    }

    private fun executeOrderedStopForSettings() {
        reconcileJob?.cancel()
        applicationScope.launch {
            teardownMutex.withLock {
                rtspStreamManager.muteAll()
                ptzController.onWindowFocusLost()

                withContext(NonCancellable) {
                    withTimeoutOrNull(MediaCaptureManager.FINALIZE_TIMEOUT_MS) {
                        mediaCaptureManager.finalizeActiveRecordings()
                    }
                }

                withContext(NonCancellable) {
                    rtspStreamManager.stopAndReleaseAll()
                }
            }
        }
    }

    private fun executeOrderedTeardownAndFinish(sessionId: Long) {
        reconcileJob?.cancel()
        rtspStreamManager.muteAll()
        ptzController.onWindowFocusLost()

        applicationScope.launch {
            teardownMutex.withLock {
                rtspStreamManager.muteAll()
                ptzController.onWindowFocusLost()

                withContext(NonCancellable) {
                    withTimeoutOrNull(MediaCaptureManager.FINALIZE_TIMEOUT_MS) {
                        mediaCaptureManager.finalizeActiveRecordings()
                    }
                }

                withContext(NonCancellable) {
                    rtspStreamManager.stopAndReleaseAll()
                }

                withContext(mainDispatcher) {
                    wakeLauncher.cancelWakeNotificationAndLocks()
                    displayMonitor.cancelWakeWatchdog()
                    finishActivityCallbacks[sessionId]?.invoke()
                }
            }
        }
    }

    private suspend fun appendLog(prefs: UserPreferences, entry: AlertLogEntry) {
        runCatching {
            alertLogRepository.append(
                entry = entry,
                maxEntries = prefs.alertLogMaxEntries,
                retentionDays = prefs.alertLogRetentionDays
            )
        }
    }

    private fun buildLogEntry(
        triggerType: TriggerType,
        cameraId: String?,
        cameraNameSnapshot: String?,
        scheduleId: String?,
        outcome: AlertOutcome,
        reasonDetail: String,
        raw: RawTapoNotification?
    ): AlertLogEntry {
        val cappedLines = raw?.textLines
            ?.take(MAX_RAW_LINES)
            ?.map { it.take(MAX_RAW_CHARS) }
            .orEmpty()
        val linesJson = if (cappedLines.isNotEmpty()) {
            JSONArray(cappedLines).toString()
        } else {
            null
        }
        return AlertLogEntry(
            timestampMs = clockProvider.now().toEpochMilli(),
            triggerType = triggerType,
            cameraId = cameraId,
            cameraNameSnapshot = cameraNameSnapshot,
            scheduleId = scheduleId,
            outcome = outcome,
            reasonDetail = reasonDetail.take(MAX_RAW_CHARS),
            rawTitle = raw?.title?.take(MAX_RAW_CHARS),
            rawText = raw?.text?.take(MAX_RAW_CHARS),
            rawBigText = raw?.bigText?.take(MAX_RAW_CHARS),
            rawSubText = raw?.subText?.take(MAX_RAW_CHARS),
            rawTextLinesJson = linesJson
        )
    }

    private data class StreamReconcileInputs(
        val machineState: WakeAlertState,
        val isActivityStarted: Boolean,
        val isDisplayOn: Boolean,
        val cameras: List<CameraConfig>,
        val splitVisibleOverride: Set<String>?,
        val gridConfig: FullscreenGridConfig = FullscreenGridConfig()
    )

    companion object {
        private const val MAX_RAW_CHARS = 512
        private const val MAX_RAW_LINES = 10
    }
}

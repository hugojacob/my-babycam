/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.alerts

import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.StreamQualityMode
import com.babycam.core.model.TriggerType
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class MonitorLifecycleState {
    IDLE_SCREEN_OFF,
    ALERT_FULLSCREEN,
    ALERT_SPLIT_MULTI,
    MANUAL_VIEWING,
    SETTINGS_GUARD
}

enum class LayoutMode {
    EMPTY,
    FULLSCREEN,
    SPLIT
}

data class AlertBadgeInfo(
    val cameraId: String,
    val triggerType: TriggerType,
    val lastAlertElapsedMs: Long
)

data class WakeAlertState(
    val lifecycleState: MonitorLifecycleState = MonitorLifecycleState.IDLE_SCREEN_OFF,
    val layoutMode: LayoutMode = LayoutMode.EMPTY,
    val focusedCameraId: String? = null,
    val activeAudioCameraId: String? = null,
    val isMuted: Boolean = false,
    val activeSessionId: Long = 0L,
    val awaitingExternalSettingsUntilElapsedMs: Long? = null,
    val preSettingsLayoutMode: LayoutMode? = null,
    val preSettingsFocusedCameraId: String? = null,
    val alertBadges: Map<String, AlertBadgeInfo> = emptyMap(),
    val audioPriorityCryUntilElapsedMs: Long = 0L,
    val qualityOverrides: Map<String, StreamQualityMode> = emptyMap(),
    val recordingCameraIds: Set<String> = emptySet()
) {
    val shouldStream: Boolean
        get() = lifecycleState != MonitorLifecycleState.IDLE_SCREEN_OFF &&
            lifecycleState != MonitorLifecycleState.SETTINGS_GUARD &&
            layoutMode != LayoutMode.EMPTY
}

sealed interface WakeAlertAction {
    data class AlertEligible(
        val cameraId: String,
        val triggerType: TriggerType,
        val enabledCameraIds: List<String>
    ) : WakeAlertAction

    data class UserOpenManual(
        val cameraId: String? = null,
        val enabledCameraIds: List<String>,
        val defaultSplitAutoAudioCameraId: String? = null
    ) : WakeAlertAction

    data class UserToggleLayout(
        val cameraId: String? = null,
        val enabledCameraIds: List<String>,
        val defaultSplitAutoAudioCameraId: String? = null
    ) : WakeAlertAction

    data class UserSelectAudioCamera(val cameraId: String) : WakeAlertAction
    data object UserToggleMute : WakeAlertAction
    data class UserCycleQualityOverride(val cameraId: String) : WakeAlertAction
    data class RecordingStateChanged(val recordingCameraIds: Set<String>) : WakeAlertAction

    data class CamerasConfigChanged(
        val enabledCameraIds: List<String>,
        val defaultSplitAutoAudioCameraId: String? = null
    ) : WakeAlertAction

    data object UserEnterSettings : WakeAlertAction

    data class UserExitSettings(
        val enabledCameraIds: List<String>,
        val defaultSplitAutoAudioCameraId: String? = null,
        val requestedCameraId: String? = null,
        val preserveManualCallerLayout: Boolean = false
    ) : WakeAlertAction

    data object BeginExternalSettingsReturnTtl : WakeAlertAction
    data object ExternalSettingsTtlExpired : WakeAlertAction
    data class RegisterActivitySession(val sessionId: Long) : WakeAlertAction

    data class ActivityOnStop(
        val sessionId: Long,
        val isChangingConfigurations: Boolean
    ) : WakeAlertAction

    data object ScreenOffDetected : WakeAlertAction
    data object WakeWatchdogExpired : WakeAlertAction
    data object PruneExpiredBadges : WakeAlertAction
}

sealed interface WakeSideEffect {
    data class WakeScreenAndLaunch(val cameraId: String) : WakeSideEffect
    data object PokeScreenTimeout : WakeSideEffect
    data object TeardownStreamsAndFinishActivity : WakeSideEffect
    data object StopStreamsForSettings : WakeSideEffect
    data object UpdateAudioAndStreams : WakeSideEffect
}

data class TransitionResult(
    val previousState: WakeAlertState,
    val newState: WakeAlertState,
    val sideEffects: List<WakeSideEffect>,
    val alertOutcome: AlertOutcome? = null
)

class WakeAlertStateMachine(
    private val monotonicClock: MonotonicClock
) {
    private val lock = Any()

    private val _state = MutableStateFlow(WakeAlertState())
    val state: StateFlow<WakeAlertState> = _state.asStateFlow()

    private val _sideEffects = MutableSharedFlow<WakeSideEffect>(extraBufferCapacity = 64)
    val sideEffects: SharedFlow<WakeSideEffect> = _sideEffects.asSharedFlow()

    fun dispatch(action: WakeAlertAction): TransitionResult {
        val result = synchronized(lock) {
            val prev = _state.value
            val computed = reduce(prev, action)
            _state.value = computed.newState
            computed
        }
        for (effect in result.sideEffects) {
            _sideEffects.tryEmit(effect)
        }
        return result
    }

    private fun reduce(prev: WakeAlertState, action: WakeAlertAction): TransitionResult {
        val nowMono = monotonicClock.elapsedRealtimeMs()

        return when (action) {
            is WakeAlertAction.AlertEligible -> handleAlertEligible(prev, action, nowMono)
            is WakeAlertAction.UserOpenManual -> handleUserOpenManual(prev, action, nowMono)
            is WakeAlertAction.UserToggleLayout -> handleUserToggleLayout(prev, action)
            is WakeAlertAction.UserSelectAudioCamera -> handleUserSelectAudio(prev, action)
            WakeAlertAction.UserToggleMute -> handleUserToggleMute(prev)
            is WakeAlertAction.UserCycleQualityOverride -> handleCycleQuality(prev, action)
            is WakeAlertAction.RecordingStateChanged -> handleRecordingChanged(prev, action)
            is WakeAlertAction.CamerasConfigChanged -> handleCamerasConfigChanged(prev, action, nowMono)
            WakeAlertAction.UserEnterSettings -> handleUserEnterSettings(prev)
            is WakeAlertAction.UserExitSettings -> handleUserExitSettings(prev, action, nowMono)
            WakeAlertAction.BeginExternalSettingsReturnTtl -> handleBeginExternalSettingsTtl(prev, nowMono)
            WakeAlertAction.ExternalSettingsTtlExpired -> handleExternalSettingsTtlExpired(prev)
            is WakeAlertAction.RegisterActivitySession -> handleRegisterSession(prev, action)
            is WakeAlertAction.ActivityOnStop -> handleActivityOnStop(prev, action, nowMono)
            WakeAlertAction.ScreenOffDetected,
            WakeAlertAction.WakeWatchdogExpired -> handleScreenOffOrWatchdog(prev)
            WakeAlertAction.PruneExpiredBadges -> handlePruneBadges(prev, nowMono)
        }
    }

    private fun handleAlertEligible(
        prev: WakeAlertState,
        action: WakeAlertAction.AlertEligible,
        nowMono: Long
    ): TransitionResult {
        if (prev.lifecycleState == MonitorLifecycleState.SETTINGS_GUARD) {
            return TransitionResult(
                previousState = prev,
                newState = prev,
                sideEffects = emptyList(),
                alertOutcome = AlertOutcome.SUPPRESSED_SETTINGS_GUARD
            )
        }

        if (action.cameraId !in action.enabledCameraIds) {
            return TransitionResult(
                previousState = prev,
                newState = prev,
                sideEffects = emptyList(),
                alertOutcome = AlertOutcome.SUPPRESSED_CAMERA_DISABLED
            )
        }

        val prunedBadges = pruneBadges(prev.alertBadges, nowMono)
        val updatedBadges = prunedBadges + (
            action.cameraId to AlertBadgeInfo(
                cameraId = action.cameraId,
                triggerType = action.triggerType,
                lastAlertElapsedMs = nowMono
            )
        )

        val (nextAudioCam, nextCryUntil) = resolveAudioOnAlert(
            prev = prev,
            alertCameraId = action.cameraId,
            triggerType = action.triggerType,
            nowMono = nowMono
        )

        return when (prev.lifecycleState) {
            MonitorLifecycleState.IDLE_SCREEN_OFF -> {
                val next = prev.copy(
                    lifecycleState = MonitorLifecycleState.ALERT_FULLSCREEN,
                    layoutMode = LayoutMode.FULLSCREEN,
                    focusedCameraId = action.cameraId,
                    activeAudioCameraId = action.cameraId,
                    isMuted = false,
                    preSettingsLayoutMode = null,
                    preSettingsFocusedCameraId = null,
                    alertBadges = updatedBadges,
                    audioPriorityCryUntilElapsedMs = if (action.triggerType == TriggerType.TAPO_BABY_CRY) {
                        nowMono + CRY_PRIORITY_DWELL_MS
                    } else {
                        0L
                    }
                )
                TransitionResult(
                    previousState = prev,
                    newState = next,
                    sideEffects = listOf(WakeSideEffect.WakeScreenAndLaunch(action.cameraId)),
                    alertOutcome = AlertOutcome.WOKE_SCREEN
                )
            }

            MonitorLifecycleState.ALERT_FULLSCREEN -> {
                if (prev.focusedCameraId == action.cameraId || action.enabledCameraIds.size <= 1) {
                    val next = prev.copy(
                        lifecycleState = MonitorLifecycleState.ALERT_FULLSCREEN,
                        layoutMode = LayoutMode.FULLSCREEN,
                        focusedCameraId = action.cameraId,
                        activeAudioCameraId = action.cameraId,
                        isMuted = false,
                        preSettingsLayoutMode = null,
                        preSettingsFocusedCameraId = null,
                        alertBadges = updatedBadges,
                        audioPriorityCryUntilElapsedMs = if (action.triggerType == TriggerType.TAPO_BABY_CRY) {
                            nowMono + CRY_PRIORITY_DWELL_MS
                        } else {
                            prev.audioPriorityCryUntilElapsedMs
                        }
                    )
                    TransitionResult(
                        previousState = prev,
                        newState = next,
                        sideEffects = listOf(
                            WakeSideEffect.PokeScreenTimeout,
                            WakeSideEffect.UpdateAudioAndStreams
                        ),
                        alertOutcome = AlertOutcome.REFRESHED_WAKE_FULLSCREEN
                    )
                } else {
                    val next = prev.copy(
                        lifecycleState = MonitorLifecycleState.ALERT_SPLIT_MULTI,
                        layoutMode = LayoutMode.SPLIT,
                        focusedCameraId = null,
                        activeAudioCameraId = nextAudioCam,
                        isMuted = false,
                        preSettingsLayoutMode = null,
                        preSettingsFocusedCameraId = null,
                        alertBadges = updatedBadges,
                        audioPriorityCryUntilElapsedMs = nextCryUntil
                    )
                    TransitionResult(
                        previousState = prev,
                        newState = next,
                        sideEffects = listOf(
                            WakeSideEffect.PokeScreenTimeout,
                            WakeSideEffect.UpdateAudioAndStreams
                        ),
                        alertOutcome = AlertOutcome.SWITCHED_MULTI_CAMERA_SPLIT
                    )
                }
            }

            MonitorLifecycleState.ALERT_SPLIT_MULTI -> {
                val next = prev.copy(
                    lifecycleState = MonitorLifecycleState.ALERT_SPLIT_MULTI,
                    layoutMode = LayoutMode.SPLIT,
                    focusedCameraId = null,
                    activeAudioCameraId = nextAudioCam,
                    isMuted = false,
                    preSettingsLayoutMode = null,
                    preSettingsFocusedCameraId = null,
                    alertBadges = updatedBadges,
                    audioPriorityCryUntilElapsedMs = nextCryUntil
                )
                TransitionResult(
                    previousState = prev,
                    newState = next,
                    sideEffects = listOf(
                        WakeSideEffect.PokeScreenTimeout,
                        WakeSideEffect.UpdateAudioAndStreams
                    ),
                    alertOutcome = AlertOutcome.REFRESHED_WAKE_SPLIT
                )
            }

            MonitorLifecycleState.MANUAL_VIEWING -> {
                val stayFullscreenSameCam =
                    (prev.layoutMode == LayoutMode.FULLSCREEN && prev.focusedCameraId == action.cameraId) ||
                        action.enabledCameraIds.size <= 1

                if (stayFullscreenSameCam) {
                    val next = prev.copy(
                        lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                        layoutMode = LayoutMode.FULLSCREEN,
                        focusedCameraId = action.cameraId,
                        activeAudioCameraId = action.cameraId,
                        isMuted = false,
                        preSettingsLayoutMode = null,
                        preSettingsFocusedCameraId = null,
                        alertBadges = updatedBadges,
                        audioPriorityCryUntilElapsedMs = if (action.triggerType == TriggerType.TAPO_BABY_CRY) {
                            nowMono + CRY_PRIORITY_DWELL_MS
                        } else {
                            prev.audioPriorityCryUntilElapsedMs
                        }
                    )
                    TransitionResult(
                        previousState = prev,
                        newState = next,
                        sideEffects = listOf(
                            WakeSideEffect.PokeScreenTimeout,
                            WakeSideEffect.UpdateAudioAndStreams
                        ),
                        alertOutcome = AlertOutcome.MANUAL_MODE_ALERT_FOCUS
                    )
                } else {
                    val switchedFromFullscreen = prev.layoutMode == LayoutMode.FULLSCREEN
                    val next = prev.copy(
                        lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                        layoutMode = LayoutMode.SPLIT,
                        focusedCameraId = null,
                        activeAudioCameraId = nextAudioCam,
                        isMuted = false,
                        preSettingsLayoutMode = null,
                        preSettingsFocusedCameraId = null,
                        alertBadges = updatedBadges,
                        audioPriorityCryUntilElapsedMs = nextCryUntil
                    )
                    TransitionResult(
                        previousState = prev,
                        newState = next,
                        sideEffects = listOf(
                            WakeSideEffect.PokeScreenTimeout,
                            WakeSideEffect.UpdateAudioAndStreams
                        ),
                        alertOutcome = if (switchedFromFullscreen) {
                            AlertOutcome.SWITCHED_MULTI_CAMERA_SPLIT
                        } else {
                            AlertOutcome.MANUAL_MODE_ALERT_FOCUS
                        }
                    )
                }
            }

            MonitorLifecycleState.SETTINGS_GUARD -> error("Handled above")
        }
    }

    private fun handleUserOpenManual(
        prev: WakeAlertState,
        action: WakeAlertAction.UserOpenManual,
        nowMono: Long
    ): TransitionResult {
        val prunedBadges = pruneBadges(prev.alertBadges, nowMono)
        val next = applyManualViewingLayout(
            base = prev.copy(
                preSettingsLayoutMode = null,
                preSettingsFocusedCameraId = null,
                alertBadges = prunedBadges
            ),
            requestedCameraId = action.cameraId,
            enabledCameraIds = action.enabledCameraIds,
            defaultSplitAutoAudioCameraId = action.defaultSplitAutoAudioCameraId
        )
        val effects = if (next.shouldStream) {
            listOf(WakeSideEffect.UpdateAudioAndStreams)
        } else {
            emptyList()
        }
        return TransitionResult(prev, next, effects)
    }

    private fun handleUserToggleLayout(
        prev: WakeAlertState,
        action: WakeAlertAction.UserToggleLayout
    ): TransitionResult {
        if (prev.lifecycleState == MonitorLifecycleState.IDLE_SCREEN_OFF ||
            prev.lifecycleState == MonitorLifecycleState.SETTINGS_GUARD
        ) {
            return TransitionResult(prev, prev, emptyList())
        }

        val enabled = action.enabledCameraIds
        if (enabled.isEmpty()) {
            val next = prev.copy(
                layoutMode = LayoutMode.EMPTY,
                focusedCameraId = null,
                activeAudioCameraId = null
            )
            return TransitionResult(prev, next, listOf(WakeSideEffect.UpdateAudioAndStreams))
        }

        val targetCam = action.cameraId?.takeIf { it in enabled }
        val next = if (targetCam != null && (prev.layoutMode == LayoutMode.SPLIT || prev.focusedCameraId != targetCam)) {
            val nextLifecycle = when (prev.lifecycleState) {
                MonitorLifecycleState.ALERT_SPLIT_MULTI -> MonitorLifecycleState.ALERT_FULLSCREEN
                else -> prev.lifecycleState
            }
            prev.copy(
                lifecycleState = nextLifecycle,
                layoutMode = LayoutMode.FULLSCREEN,
                focusedCameraId = targetCam,
                activeAudioCameraId = targetCam
            )
        } else if (enabled.size > 1) {
            val nextLifecycle = when (prev.lifecycleState) {
                MonitorLifecycleState.ALERT_FULLSCREEN -> MonitorLifecycleState.ALERT_SPLIT_MULTI
                else -> prev.lifecycleState
            }
            val splitAudio = prev.activeAudioCameraId?.takeIf { it in enabled }
                ?: action.defaultSplitAutoAudioCameraId?.takeIf { it in enabled }
                ?: enabled.first()
            prev.copy(
                lifecycleState = nextLifecycle,
                layoutMode = LayoutMode.SPLIT,
                focusedCameraId = null,
                activeAudioCameraId = splitAudio
            )
        } else {
            val sole = enabled.first()
            val nextLifecycle = when (prev.lifecycleState) {
                MonitorLifecycleState.ALERT_SPLIT_MULTI -> MonitorLifecycleState.ALERT_FULLSCREEN
                else -> prev.lifecycleState
            }
            prev.copy(
                lifecycleState = nextLifecycle,
                layoutMode = LayoutMode.FULLSCREEN,
                focusedCameraId = sole,
                activeAudioCameraId = sole
            )
        }

        return TransitionResult(prev, next, listOf(WakeSideEffect.UpdateAudioAndStreams))
    }

    private fun handleUserSelectAudio(
        prev: WakeAlertState,
        action: WakeAlertAction.UserSelectAudioCamera
    ): TransitionResult {
        if (!prev.shouldStream) return TransitionResult(prev, prev, emptyList())
        // Manual speaker taps override cry priority dwell immediately
        val next = prev.copy(
            activeAudioCameraId = action.cameraId,
            audioPriorityCryUntilElapsedMs = 0L
        )
        return TransitionResult(prev, next, listOf(WakeSideEffect.UpdateAudioAndStreams))
    }

    private fun handleUserToggleMute(prev: WakeAlertState): TransitionResult {
        if (!prev.shouldStream) return TransitionResult(prev, prev, emptyList())
        val next = prev.copy(isMuted = !prev.isMuted)
        return TransitionResult(prev, next, listOf(WakeSideEffect.UpdateAudioAndStreams))
    }

    private fun handleCycleQuality(
        prev: WakeAlertState,
        action: WakeAlertAction.UserCycleQualityOverride
    ): TransitionResult {
        if (!prev.shouldStream) return TransitionResult(prev, prev, emptyList())
        // Tier is locked while actively recording
        if (action.cameraId in prev.recordingCameraIds) {
            return TransitionResult(prev, prev, emptyList())
        }

        val current = prev.qualityOverrides[action.cameraId] ?: StreamQualityMode.AUTO
        val nextMode = when (current) {
            StreamQualityMode.AUTO -> StreamQualityMode.FORCED_SD
            StreamQualityMode.FORCED_SD -> StreamQualityMode.FORCED_HD
            StreamQualityMode.FORCED_HD -> StreamQualityMode.AUTO
        }
        val nextOverrides = if (nextMode == StreamQualityMode.AUTO) {
            prev.qualityOverrides - action.cameraId
        } else {
            prev.qualityOverrides + (action.cameraId to nextMode)
        }
        val next = prev.copy(qualityOverrides = nextOverrides)
        return TransitionResult(prev, next, listOf(WakeSideEffect.UpdateAudioAndStreams))
    }

    private fun handleRecordingChanged(
        prev: WakeAlertState,
        action: WakeAlertAction.RecordingStateChanged
    ): TransitionResult {
        val next = prev.copy(recordingCameraIds = action.recordingCameraIds)
        val effects = if (next.shouldStream) {
            listOf(WakeSideEffect.UpdateAudioAndStreams)
        } else {
            emptyList()
        }
        return TransitionResult(prev, next, effects)
    }

    private fun handleCamerasConfigChanged(
        prev: WakeAlertState,
        action: WakeAlertAction.CamerasConfigChanged,
        nowMono: Long
    ): TransitionResult {
        val enabled = action.enabledCameraIds
        val enabledSet = enabled.toSet()

        val sanitizedBadges = pruneBadges(prev.alertBadges, nowMono).filterKeys { it in enabledSet }
        val sanitizedQuality = prev.qualityOverrides.filterKeys { it in enabledSet }
        val sanitizedRecording = prev.recordingCameraIds.filterTo(LinkedHashSet()) { it in enabledSet }

        if (prev.lifecycleState == MonitorLifecycleState.IDLE_SCREEN_OFF ||
            prev.lifecycleState == MonitorLifecycleState.SETTINGS_GUARD
        ) {
            val next = prev.copy(
                alertBadges = sanitizedBadges,
                qualityOverrides = sanitizedQuality,
                recordingCameraIds = sanitizedRecording
            )
            return TransitionResult(prev, next, emptyList())
        }

        val next = when {
            enabled.isEmpty() -> {
                prev.copy(
                    layoutMode = LayoutMode.EMPTY,
                    focusedCameraId = null,
                    activeAudioCameraId = null,
                    alertBadges = sanitizedBadges,
                    qualityOverrides = sanitizedQuality,
                    recordingCameraIds = sanitizedRecording
                )
            }
            enabled.size == 1 -> {
                val sole = enabled.first()
                val nextLifecycle = if (prev.lifecycleState == MonitorLifecycleState.ALERT_SPLIT_MULTI) {
                    MonitorLifecycleState.ALERT_FULLSCREEN
                } else {
                    prev.lifecycleState
                }
                prev.copy(
                    lifecycleState = nextLifecycle,
                    layoutMode = LayoutMode.FULLSCREEN,
                    focusedCameraId = sole,
                    activeAudioCameraId = sole,
                    alertBadges = sanitizedBadges,
                    qualityOverrides = sanitizedQuality,
                    recordingCameraIds = sanitizedRecording
                )
            }
            else -> {
                val base = prev.copy(
                    alertBadges = sanitizedBadges,
                    qualityOverrides = sanitizedQuality,
                    recordingCameraIds = sanitizedRecording
                )
                when (base.layoutMode) {
                    LayoutMode.EMPTY -> {
                        val audioCam = action.defaultSplitAutoAudioCameraId?.takeIf { it in enabledSet }
                            ?: enabled.first()
                        base.copy(
                            layoutMode = LayoutMode.SPLIT,
                            focusedCameraId = null,
                            activeAudioCameraId = audioCam
                        )
                    }
                    LayoutMode.FULLSCREEN -> {
                        val focused = base.focusedCameraId
                        if (focused != null && focused in enabledSet) {
                            val audioCam = base.activeAudioCameraId?.takeIf { it in enabledSet } ?: focused
                            base.copy(activeAudioCameraId = audioCam)
                        } else {
                            val nextLifecycle = if (base.lifecycleState == MonitorLifecycleState.ALERT_FULLSCREEN) {
                                MonitorLifecycleState.ALERT_SPLIT_MULTI
                            } else {
                                base.lifecycleState
                            }
                            val audioCam = base.activeAudioCameraId?.takeIf { it in enabledSet }
                                ?: action.defaultSplitAutoAudioCameraId?.takeIf { it in enabledSet }
                                ?: enabled.first()
                            base.copy(
                                lifecycleState = nextLifecycle,
                                layoutMode = LayoutMode.SPLIT,
                                focusedCameraId = null,
                                activeAudioCameraId = audioCam
                            )
                        }
                    }
                    LayoutMode.SPLIT -> {
                        val audioCam = base.activeAudioCameraId?.takeIf { it in enabledSet }
                            ?: action.defaultSplitAutoAudioCameraId?.takeIf { it in enabledSet }
                            ?: enabled.first()
                        base.copy(activeAudioCameraId = audioCam)
                    }
                }
            }
        }

        val effects = if (next.shouldStream || prev.shouldStream) {
            listOf(WakeSideEffect.UpdateAudioAndStreams)
        } else {
            emptyList()
        }
        return TransitionResult(prev, next, effects)
    }

    private fun handleUserEnterSettings(prev: WakeAlertState): TransitionResult {
        if (prev.lifecycleState == MonitorLifecycleState.SETTINGS_GUARD) {
            return TransitionResult(prev, prev, emptyList())
        }
        val wasStreaming = prev.shouldStream
        val preserveSnapshot = prev.lifecycleState == MonitorLifecycleState.MANUAL_VIEWING
        val next = prev.copy(
            lifecycleState = MonitorLifecycleState.SETTINGS_GUARD,
            layoutMode = LayoutMode.EMPTY,
            focusedCameraId = null,
            activeAudioCameraId = null,
            preSettingsLayoutMode = if (preserveSnapshot) prev.layoutMode else null,
            preSettingsFocusedCameraId = if (preserveSnapshot) prev.focusedCameraId else null
        )
        val effects = if (wasStreaming) listOf(WakeSideEffect.StopStreamsForSettings) else emptyList()
        return TransitionResult(prev, next, effects)
    }

    private fun handleUserExitSettings(
        prev: WakeAlertState,
        action: WakeAlertAction.UserExitSettings,
        nowMono: Long
    ): TransitionResult {
        if (prev.lifecycleState != MonitorLifecycleState.SETTINGS_GUARD) {
            return TransitionResult(prev, prev, emptyList())
        }
        val prunedBadges = pruneBadges(prev.alertBadges, nowMono)
        val effectiveRequestedCameraId = when {
            action.requestedCameraId != null && action.requestedCameraId in action.enabledCameraIds ->
                action.requestedCameraId
            action.preserveManualCallerLayout &&
                prev.preSettingsLayoutMode == LayoutMode.FULLSCREEN &&
                prev.preSettingsFocusedCameraId != null &&
                prev.preSettingsFocusedCameraId in action.enabledCameraIds ->
                prev.preSettingsFocusedCameraId
            else -> null
        }
        val next = applyManualViewingLayout(
            base = prev.copy(
                awaitingExternalSettingsUntilElapsedMs = null,
                preSettingsLayoutMode = null,
                preSettingsFocusedCameraId = null,
                alertBadges = prunedBadges
            ),
            requestedCameraId = effectiveRequestedCameraId,
            enabledCameraIds = action.enabledCameraIds,
            defaultSplitAutoAudioCameraId = action.defaultSplitAutoAudioCameraId
        )
        val effects = if (next.shouldStream) {
            listOf(WakeSideEffect.UpdateAudioAndStreams)
        } else {
            emptyList()
        }
        return TransitionResult(prev, next, effects)
    }

    private fun handleBeginExternalSettingsTtl(
        prev: WakeAlertState,
        nowMono: Long
    ): TransitionResult {
        val next = prev.copy(
            awaitingExternalSettingsUntilElapsedMs = nowMono + EXTERNAL_SETTINGS_TTL_MS
        )
        return TransitionResult(prev, next, emptyList())
    }

    private fun handleExternalSettingsTtlExpired(prev: WakeAlertState): TransitionResult {
        if (prev.lifecycleState != MonitorLifecycleState.SETTINGS_GUARD ||
            prev.awaitingExternalSettingsUntilElapsedMs == null
        ) {
            return TransitionResult(prev, prev, emptyList())
        }
        val next = WakeAlertState(
            lifecycleState = MonitorLifecycleState.IDLE_SCREEN_OFF,
            layoutMode = LayoutMode.EMPTY,
            focusedCameraId = null,
            activeAudioCameraId = null,
            isMuted = false,
            activeSessionId = prev.activeSessionId,
            awaitingExternalSettingsUntilElapsedMs = null,
            preSettingsLayoutMode = null,
            preSettingsFocusedCameraId = null,
            alertBadges = emptyMap(),
            audioPriorityCryUntilElapsedMs = 0L,
            qualityOverrides = emptyMap(),
            recordingCameraIds = emptySet()
        )
        return TransitionResult(prev, next, emptyList())
    }

    private fun handleRegisterSession(
        prev: WakeAlertState,
        action: WakeAlertAction.RegisterActivitySession
    ): TransitionResult {
        val next = prev.copy(activeSessionId = action.sessionId)
        return TransitionResult(prev, next, emptyList())
    }

    private fun handleActivityOnStop(
        prev: WakeAlertState,
        action: WakeAlertAction.ActivityOnStop,
        nowMono: Long
    ): TransitionResult {
        if (action.isChangingConfigurations) {
            return TransitionResult(prev, prev, emptyList())
        }
        if (action.sessionId != prev.activeSessionId) {
            // Stale onStop from an older Activity instance must not tear down a new wake session
            return TransitionResult(prev, prev, emptyList())
        }

        val ttl = prev.awaitingExternalSettingsUntilElapsedMs
        if (prev.lifecycleState == MonitorLifecycleState.SETTINGS_GUARD && ttl != null && nowMono < ttl) {
            // Keep SETTINGS_GUARD alive while user interacts with external OS settings within 2-min TTL
            return TransitionResult(prev, prev, emptyList())
        }

        return handleScreenOffOrWatchdog(prev)
    }

    private fun handleScreenOffOrWatchdog(prev: WakeAlertState): TransitionResult {
        val next = WakeAlertState(
            lifecycleState = MonitorLifecycleState.IDLE_SCREEN_OFF,
            layoutMode = LayoutMode.EMPTY,
            focusedCameraId = null,
            activeAudioCameraId = null,
            isMuted = false,
            activeSessionId = prev.activeSessionId,
            awaitingExternalSettingsUntilElapsedMs = null,
            preSettingsLayoutMode = null,
            preSettingsFocusedCameraId = null,
            alertBadges = emptyMap(),
            audioPriorityCryUntilElapsedMs = 0L,
            qualityOverrides = emptyMap(),
            recordingCameraIds = emptySet()
        )
        return TransitionResult(
            previousState = prev,
            newState = next,
            sideEffects = listOf(WakeSideEffect.TeardownStreamsAndFinishActivity)
        )
    }

    private fun handlePruneBadges(
        prev: WakeAlertState,
        nowMono: Long
    ): TransitionResult {
        val pruned = pruneBadges(prev.alertBadges, nowMono)
        if (pruned.size == prev.alertBadges.size) {
            return TransitionResult(prev, prev, emptyList())
        }
        return TransitionResult(prev, prev.copy(alertBadges = pruned), emptyList())
    }

    private fun applyManualViewingLayout(
        base: WakeAlertState,
        requestedCameraId: String?,
        enabledCameraIds: List<String>,
        defaultSplitAutoAudioCameraId: String?
    ): WakeAlertState {
        return when {
            enabledCameraIds.isEmpty() -> base.copy(
                lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                layoutMode = LayoutMode.EMPTY,
                focusedCameraId = null,
                activeAudioCameraId = null,
                isMuted = false
            )
            requestedCameraId != null && requestedCameraId in enabledCameraIds -> base.copy(
                lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                layoutMode = LayoutMode.FULLSCREEN,
                focusedCameraId = requestedCameraId,
                activeAudioCameraId = requestedCameraId,
                isMuted = false
            )
            enabledCameraIds.size == 1 -> {
                val sole = enabledCameraIds.first()
                base.copy(
                    lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                    layoutMode = LayoutMode.FULLSCREEN,
                    focusedCameraId = sole,
                    activeAudioCameraId = sole,
                    isMuted = false
                )
            }
            else -> {
                val audioCam = defaultSplitAutoAudioCameraId?.takeIf { it in enabledCameraIds }
                    ?: enabledCameraIds.first()
                base.copy(
                    lifecycleState = MonitorLifecycleState.MANUAL_VIEWING,
                    layoutMode = LayoutMode.SPLIT,
                    focusedCameraId = null,
                    activeAudioCameraId = audioCam,
                    isMuted = false
                )
            }
        }
    }

    private fun resolveAudioOnAlert(
        prev: WakeAlertState,
        alertCameraId: String,
        triggerType: TriggerType,
        nowMono: Long
    ): Pair<String, Long> {
        val currentAudioCam = prev.activeAudioCameraId
        val cryDwellActive = prev.audioPriorityCryUntilElapsedMs > nowMono

        return when {
            triggerType == TriggerType.TAPO_BABY_CRY -> {
                alertCameraId to (nowMono + CRY_PRIORITY_DWELL_MS)
            }
            cryDwellActive && currentAudioCam != null && currentAudioCam != alertCameraId -> {
                // Respect 30s TAPO_BABY_CRY priority dwell over ONVIF_MOTION
                currentAudioCam to prev.audioPriorityCryUntilElapsedMs
            }
            else -> {
                alertCameraId to prev.audioPriorityCryUntilElapsedMs
            }
        }
    }

    private fun pruneBadges(
        badges: Map<String, AlertBadgeInfo>,
        nowMono: Long
    ): Map<String, AlertBadgeInfo> {
        if (badges.isEmpty()) return badges
        return badges.filterValues { info ->
            nowMono - info.lastAlertElapsedMs < BADGE_EXPIRY_MS
        }
    }

    companion object {
        const val BADGE_EXPIRY_MS = 300_000L
        const val CRY_PRIORITY_DWELL_MS = 30_000L
        const val EXTERNAL_SETTINGS_TTL_MS = 120_000L
    }
}

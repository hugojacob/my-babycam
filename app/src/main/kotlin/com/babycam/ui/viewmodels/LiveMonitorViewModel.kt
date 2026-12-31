/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import android.view.TextureView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.babycam.coordinator.AlertCoordinator
import com.babycam.coordinator.PtzControlState
import com.babycam.coordinator.PtzController
import com.babycam.core.alerts.FullscreenGridResolver
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.alerts.WakeAlertState
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.UserPreferencesRepository
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.impl.MediaCaptureManager
import com.babycam.core.streaming.impl.RtspStreamManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LiveMonitorUiState(
    val wakeState: WakeAlertState = WakeAlertState(),
    val allCameras: List<CameraConfig> = emptyList(),
    val enabledCameras: List<CameraConfig> = emptyList(),
    val splitOrderedCameras: List<CameraConfig> = emptyList(),
    val diagnosticsByCamera: Map<String, PlayerDiagnostics> = emptyMap(),
    val recordingElapsedSecByCamera: Map<String, Long> = emptyMap(),
    val ptzStatusByCamera: Map<String, PtzControlState> = emptyMap(),
    val defaultSplitAutoAudioCameraId: String? = null,
    val fullscreenGridConfig: FullscreenGridConfig = FullscreenGridConfig(),
    val cryPriorityCameraId: String? = null,
    val statusMessage: String? = null
)

class LiveMonitorViewModel(
    private val alertCoordinator: AlertCoordinator,
    private val cameraRepository: CameraRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val rtspStreamManager: RtspStreamManager,
    private val mediaCaptureManager: MediaCaptureManager,
    private val ptzController: PtzController,
    private val monotonicClock: MonotonicClock
) : ViewModel() {

    private val _statusMessage = MutableStateFlow<String?>(null)

    private val baseStreamFlow = combine(
        alertCoordinator.state,
        cameraRepository.cameras,
        rtspStreamManager.diagnosticsByCamera,
        mediaCaptureManager.recordingElapsedSecByCamera,
        ptzController.ptzStatus
    ) { wakeState, cameras, diagnostics, elapsed, ptz ->
        StreamSnapshot(wakeState, cameras, diagnostics, elapsed, ptz)
    }

    val uiState: StateFlow<LiveMonitorUiState> = combine(
        baseStreamFlow,
        userPreferencesRepository.preferences,
        _statusMessage
    ) { snapshot, prefs, message ->
        val sortedAll = snapshot.cameras
            .sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id })
        val enabled = sortedAll.filter { it.enabled }
        val alertBadges = snapshot.wakeState.alertBadges
        val orderedSplit = if (enabled.size > 6 && alertBadges.isNotEmpty()) {
            enabled.sortedWith(
                compareByDescending<CameraConfig> { it.id in alertBadges }
                    .thenByDescending { alertBadges[it.id]?.lastAlertElapsedMs ?: Long.MIN_VALUE }
                    .thenBy { it.sortOrder }
                    .thenBy { it.id }
            )
        } else {
            enabled
        }
        val nowMono = monotonicClock.elapsedRealtimeMs()
        val cryPriorityCam = if (snapshot.wakeState.audioPriorityCryUntilElapsedMs > nowMono) {
            snapshot.wakeState.activeAudioCameraId
        } else {
            null
        }
        LiveMonitorUiState(
            wakeState = snapshot.wakeState,
            allCameras = sortedAll,
            enabledCameras = enabled,
            splitOrderedCameras = orderedSplit,
            diagnosticsByCamera = snapshot.diagnostics,
            recordingElapsedSecByCamera = snapshot.elapsed,
            ptzStatusByCamera = snapshot.ptz,
            defaultSplitAutoAudioCameraId = prefs.defaultSplitAutoAudioCameraId,
            fullscreenGridConfig = prefs.fullscreenGridConfig,
            cryPriorityCameraId = cryPriorityCam,
            statusMessage = message
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LiveMonitorUiState()
    )

    fun toggleSplitView() {
        val current = uiState.value
        alertCoordinator.dispatch(
            WakeAlertAction.UserToggleLayout(
                cameraId = null,
                enabledCameraIds = current.enabledCameras.map { it.id },
                defaultSplitAutoAudioCameraId = current.defaultSplitAutoAudioCameraId,
                preferImmersiveOnSplit = current.fullscreenGridConfig.preferImmersiveOnSplit
            )
        )
    }

    fun enterImmersiveGrid() {
        val current = uiState.value
        val plan = FullscreenGridResolver.resolve(
            config = current.fullscreenGridConfig,
            enabledCameras = current.enabledCameras,
            promotedAlertCameraIds = current.wakeState.promotedAlertCameraIds,
            alertBadges = current.wakeState.alertBadges,
            recordingCameraIds = current.wakeState.recordingCameraIds,
            activeAudioCameraId = current.wakeState.activeAudioCameraId
        )
        alertCoordinator.dispatch(
            WakeAlertAction.UserSetImmersiveGrid(
                enabled = true,
                visibleGridCameraIds = plan.effectiveCameraIds
            )
        )
    }

    fun exitImmersiveGrid() {
        alertCoordinator.dispatch(WakeAlertAction.UserSetImmersiveGrid(enabled = false))
    }

    fun applyFullscreenGridConfig(config: FullscreenGridConfig) {
        val current = uiState.value
        val enabledIds = current.enabledCameras.mapTo(HashSet()) { it.id }
        val normalized = config.normalized(enabledIds)
        val plan = FullscreenGridResolver.resolve(
            config = normalized,
            enabledCameras = current.enabledCameras,
            promotedAlertCameraIds = emptyList(),
            alertBadges = current.wakeState.alertBadges,
            recordingCameraIds = current.wakeState.recordingCameraIds,
            activeAudioCameraId = current.wakeState.activeAudioCameraId
        )
        viewModelScope.launch {
            userPreferencesRepository.update { prefs ->
                prefs.copy(fullscreenGridConfig = normalized)
            }
            alertCoordinator.dispatch(
                WakeAlertAction.UserApplyGridConfig(
                    visibleGridCameraIds = plan.effectiveCameraIds,
                    defaultSplitAutoAudioCameraId = current.defaultSplitAutoAudioCameraId
                )
            )
        }
    }

    fun dismissPromotedAlert(cameraId: String) {
        val current = uiState.value
        val remainingPromoted = current.wakeState.promotedAlertCameraIds.filterNot { it == cameraId }
        val fallbackPlan = FullscreenGridResolver.resolve(
            config = current.fullscreenGridConfig,
            enabledCameras = current.enabledCameras,
            promotedAlertCameraIds = remainingPromoted,
            alertBadges = current.wakeState.alertBadges,
            recordingCameraIds = current.wakeState.recordingCameraIds,
            activeAudioCameraId = current.wakeState.activeAudioCameraId
        )
        alertCoordinator.dispatch(
            WakeAlertAction.UserDismissPromotedAlert(
                cameraId = cameraId,
                fallbackAudioCameraId = fallbackPlan.effectiveCameraIds.firstOrNull()
            )
        )
    }

    fun selectCameraFullscreen(cameraId: String) {
        val current = uiState.value
        alertCoordinator.dispatch(
            WakeAlertAction.UserToggleLayout(
                cameraId = cameraId,
                enabledCameraIds = current.enabledCameras.map { it.id },
                defaultSplitAutoAudioCameraId = current.defaultSplitAutoAudioCameraId
            )
        )
    }

    fun selectAudioCamera(cameraId: String, unmuteIfMuted: Boolean = false) {
        alertCoordinator.dispatch(
            WakeAlertAction.UserSelectAudioCamera(
                cameraId = cameraId,
                unmuteIfMuted = unmuteIfMuted
            )
        )
    }

    fun toggleMute() {
        alertCoordinator.dispatch(WakeAlertAction.UserToggleMute)
    }

    fun cycleQualityOverride(cameraId: String) {
        val isLocked = rtspStreamManager.isTierLocked(cameraId) ||
            cameraId in uiState.value.wakeState.recordingCameraIds
        if (isLocked) {
            _statusMessage.value = "Quality locked while recording"
            return
        }
        alertCoordinator.dispatch(WakeAlertAction.UserCycleQualityOverride(cameraId))
    }

    fun retryTile(cameraId: String) {
        rtspStreamManager.retryTile(cameraId)
    }

    fun attachSurface(cameraId: String, surface: Any) {
        rtspStreamManager.attachSurface(cameraId, surface)
    }

    fun detachSurface(cameraId: String, surfaceHandle: Any? = null) {
        rtspStreamManager.detachSurface(cameraId, surfaceHandle)
    }

    fun updateVisibleSplitCameraIds(visibleIds: Set<String>?) {
        alertCoordinator.updateVisibleSplitCameraIds(visibleIds)
    }

    fun captureSnapshot(camera: CameraConfig, textureView: TextureView?) {
        if (textureView == null) {
            _statusMessage.value = "Video surface not ready"
            return
        }
        val diag = uiState.value.diagnosticsByCamera[camera.id]
        val w = diag?.videoWidth ?: 0
        val h = diag?.videoHeight ?: 0
        viewModelScope.launch {
            val result = mediaCaptureManager.captureSnapshot(
                cameraId = camera.id,
                cameraName = camera.displayName,
                textureViewHandle = textureView,
                videoWidth = w,
                videoHeight = h
            )
            _statusMessage.value = result.fold(
                onSuccess = { filename -> "Snapshot saved: $filename" },
                onFailure = { err -> err.message ?: "Snapshot failed" }
            )
        }
    }

    fun toggleRecording(camera: CameraConfig) {
        val isRecording = camera.id in uiState.value.wakeState.recordingCameraIds
        viewModelScope.launch {
            if (isRecording) {
                val res = mediaCaptureManager.stopRecording(camera.id)
                _statusMessage.value = res.fold(
                    onSuccess = { name ->
                        if (name != null) "Recording saved: $name" else "Recording stopped"
                    },
                    onFailure = { err -> err.message ?: "Failed to save recording" }
                )
            } else {
                val res = mediaCaptureManager.startRecording(camera.id, camera.displayName)
                if (res.isFailure) {
                    _statusMessage.value = res.exceptionOrNull()?.message ?: "Recording failed to start"
                }
            }
        }
    }

    fun onJoystickMove(cameraId: String, pan: Float, tilt: Float) {
        ptzController.onJoystickMove(cameraId, pan, tilt)
    }

    fun onPtzStop(cameraId: String) {
        ptzController.onStopRequest(cameraId)
    }

    fun onPtzFocusLost() {
        ptzController.onWindowFocusLost()
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    private data class StreamSnapshot(
        val wakeState: WakeAlertState,
        val cameras: List<CameraConfig>,
        val diagnostics: Map<String, PlayerDiagnostics>,
        val elapsed: Map<String, Long>,
        val ptz: Map<String, PtzControlState>
    )

    class Factory(
        private val alertCoordinator: AlertCoordinator,
        private val cameraRepository: CameraRepository,
        private val userPreferencesRepository: UserPreferencesRepository,
        private val rtspStreamManager: RtspStreamManager,
        private val mediaCaptureManager: MediaCaptureManager,
        private val ptzController: PtzController,
        private val monotonicClock: MonotonicClock
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LiveMonitorViewModel(
                alertCoordinator = alertCoordinator,
                cameraRepository = cameraRepository,
                userPreferencesRepository = userPreferencesRepository,
                rtspStreamManager = rtspStreamManager,
                mediaCaptureManager = mediaCaptureManager,
                ptzController = ptzController,
                monotonicClock = monotonicClock
            ) as T
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.babycam.coordinator.AlertCoordinator
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.ScheduleRepository
import com.babycam.core.model.TriggerType
import com.babycam.core.onvif.PullPointHealth
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CameraHealthDisplay(
    val label: String,
    val isHealthy: Boolean
)

data class CameraListItemUi(
    val camera: CameraConfig,
    val activeScheduleCount: Int,
    val totalScheduleCount: Int,
    val health: CameraHealthDisplay
)

data class CameraListUiState(
    val cameras: List<CameraListItemUi> = emptyList()
)

class CameraListViewModel(
    private val cameraRepository: CameraRepository,
    private val scheduleRepository: ScheduleRepository,
    private val alertCoordinator: AlertCoordinator,
    private val monotonicClock: MonotonicClock
) : ViewModel() {

    val uiState: StateFlow<CameraListUiState> = combine(
        cameraRepository.cameras,
        scheduleRepository.schedules,
        alertCoordinator.pullPointHealth
    ) { cameras, schedules, healthMap ->
        val schedulesByCam = schedules.groupBy { it.cameraId }
        val nowMono = monotonicClock.elapsedRealtimeMs()
        val sorted = cameras.sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id })
        CameraListUiState(
            cameras = sorted.map { cam ->
                val camSchedules = schedulesByCam[cam.id].orEmpty()
                val activeCount = camSchedules.count { it.enabled }
                val health = formatHealth(cam, camSchedules, healthMap[cam.id], nowMono)
                CameraListItemUi(
                    camera = cam,
                    activeScheduleCount = activeCount,
                    totalScheduleCount = camSchedules.size,
                    health = health
                )
            }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = CameraListUiState()
    )

    fun setCameraEnabled(cameraId: String, enabled: Boolean) {
        viewModelScope.launch {
            cameraRepository.setEnabled(cameraId, enabled)
        }
    }

    fun deleteCamera(cameraId: String) {
        viewModelScope.launch {
            cameraRepository.delete(cameraId)
        }
    }

    private fun formatHealth(
        camera: CameraConfig,
        schedules: List<CameraSchedule>,
        health: PullPointHealth?,
        nowMono: Long
    ): CameraHealthDisplay {
        if (!camera.enabled) {
            return CameraHealthDisplay("Camera disabled", isHealthy = false)
        }
        if (camera.requiresPasswordReentry) {
            return CameraHealthDisplay("Password re-entry needed", isHealthy = false)
        }
        val hasMotionSchedule = schedules.any { it.enabled && TriggerType.ONVIF_MOTION in it.triggers }
        if (!hasMotionSchedule && health == null) {
            return CameraHealthDisplay("Cry alerts only (no motion)", isHealthy = true)
        }
        return when (health) {
            is PullPointHealth.Connected -> {
                val ageSec = ((nowMono - health.lastPollElapsedMs) / 1_000L).coerceAtLeast(0L)
                CameraHealthDisplay("Motion alerts: Active (${ageSec}s ago)", isHealthy = true)
            }
            is PullPointHealth.Reconnecting -> {
                CameraHealthDisplay("Motion alerts: Reconnecting (#${health.attempt})", isHealthy = false)
            }
            is PullPointHealth.Unsupported -> {
                CameraHealthDisplay("Motion unsupported · use Tapo Cry", isHealthy = false)
            }
            is PullPointHealth.AuthOrClockError -> {
                CameraHealthDisplay("Auth/Clock error: ${health.reason}", isHealthy = false)
            }
            PullPointHealth.Paused, null -> {
                CameraHealthDisplay("Motion alerts: Paused", isHealthy = false)
            }
        }
    }

    class Factory(
        private val cameraRepository: CameraRepository,
        private val scheduleRepository: ScheduleRepository,
        private val alertCoordinator: AlertCoordinator,
        private val monotonicClock: MonotonicClock
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CameraListViewModel(
                cameraRepository = cameraRepository,
                scheduleRepository = scheduleRepository,
                alertCoordinator = alertCoordinator,
                monotonicClock = monotonicClock
            ) as T
    }
}

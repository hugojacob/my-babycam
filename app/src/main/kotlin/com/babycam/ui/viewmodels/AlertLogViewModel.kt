/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.babycam.core.alerts.HistoricalMatchPreview
import com.babycam.core.alerts.TapoNotificationMatcher
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertLogRepository
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.TriggerType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray

enum class AlertLogFilter(val label: String) {
    ALL("All"),
    WOKE("Woke"),
    IGNORED("Ignored"),
    UNMATCHED("Unmatched")
}

data class NotificationTextChip(
    val sourceLabel: String,
    val value: String
)

data class TapoTextPickerState(
    val entry: AlertLogEntry,
    val chips: List<NotificationTextChip>,
    val selectedText: String = "",
    val targetCameraId: String? = null,
    val preview: HistoricalMatchPreview = HistoricalMatchPreview(0, null),
    val appliedFeedback: String? = null
)

data class AlertLogUiState(
    val selectedFilter: AlertLogFilter = AlertLogFilter.ALL,
    val allEntriesCount: Int = 0,
    val filteredEntries: List<AlertLogEntry> = emptyList(),
    val cameras: List<CameraConfig> = emptyList(),
    val pickerState: TapoTextPickerState? = null,
    val showClearConfirmDialog: Boolean = false
)

class AlertLogViewModel(
    private val alertLogRepository: AlertLogRepository,
    private val cameraRepository: CameraRepository,
    private val tapoNotificationMatcher: TapoNotificationMatcher
) : ViewModel() {

    private val _selectedFilter = MutableStateFlow(AlertLogFilter.ALL)
    private val _pickerState = MutableStateFlow<TapoTextPickerState?>(null)
    private val _showClearDialog = MutableStateFlow(false)
    private var latestLogs: List<AlertLogEntry> = emptyList()

    val uiState: StateFlow<AlertLogUiState> = combine(
        alertLogRepository.observeLogs(),
        cameraRepository.cameras,
        _selectedFilter,
        _pickerState,
        _showClearDialog
    ) { logs, cameras, filter, picker, showClear ->
        latestLogs = logs
        val filtered = when (filter) {
            AlertLogFilter.ALL -> logs
            AlertLogFilter.WOKE -> logs.filter {
                it.outcome == AlertOutcome.WOKE_SCREEN ||
                    it.outcome == AlertOutcome.REFRESHED_WAKE_FULLSCREEN ||
                    it.outcome == AlertOutcome.REFRESHED_WAKE_SPLIT ||
                    it.outcome == AlertOutcome.SWITCHED_MULTI_CAMERA_SPLIT ||
                    it.outcome == AlertOutcome.MANUAL_MODE_ALERT_FOCUS
            }
            AlertLogFilter.IGNORED -> logs.filter {
                it.outcome == AlertOutcome.SUPPRESSED_SETTINGS_GUARD ||
                    it.outcome == AlertOutcome.SUPPRESSED_SCHEDULE_INACTIVE ||
                    it.outcome == AlertOutcome.SUPPRESSED_CAMERA_DISABLED ||
                    it.outcome == AlertOutcome.SUPPRESSED_DEBOUNCE
            }
            AlertLogFilter.UNMATCHED -> logs.filter {
                it.outcome == AlertOutcome.UNMATCHED_TAPO_NOTIFICATION
            }
        }
        val sortedCams = cameras.sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id })
        AlertLogUiState(
            selectedFilter = filter,
            allEntriesCount = logs.size,
            filteredEntries = filtered,
            cameras = sortedCams,
            pickerState = picker,
            showClearConfirmDialog = showClear
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AlertLogUiState()
    )

    fun selectFilter(filter: AlertLogFilter) {
        _selectedFilter.value = filter
    }

    fun requestClearLog() {
        _showClearDialog.value = true
    }

    fun dismissClearLog() {
        _showClearDialog.value = false
    }

    fun confirmClearLog() {
        _showClearDialog.value = false
        viewModelScope.launch {
            alertLogRepository.clearAll()
        }
    }

    fun openTextPicker(entry: AlertLogEntry) {
        if (entry.triggerType != TriggerType.TAPO_BABY_CRY) return
        val chips = extractNotificationChips(entry)
        if (chips.isEmpty()) return

        val initialText = chips.first().value
        val defaultCamId = entry.cameraId ?: uiState.value.cameras.firstOrNull()?.id
        val preview = tapoNotificationMatcher.previewHistoricalMatch(initialText, latestLogs)

        _pickerState.value = TapoTextPickerState(
            entry = entry,
            chips = chips,
            selectedText = initialText,
            targetCameraId = defaultCamId,
            preview = preview
        )
    }

    fun dismissTextPicker() {
        _pickerState.value = null
    }

    fun selectPickerText(text: String) {
        val preview = tapoNotificationMatcher.previewHistoricalMatch(text, latestLogs)
        _pickerState.update { current ->
            current?.copy(
                selectedText = text,
                preview = preview,
                appliedFeedback = null
            )
        }
    }

    fun selectTargetCamera(cameraId: String) {
        _pickerState.update { current ->
            current?.copy(targetCameraId = cameraId, appliedFeedback = null)
        }
    }

    fun applyAsTapoName() {
        val picker = _pickerState.value ?: return
        val camId = picker.targetCameraId ?: return
        val value = picker.selectedText.trim()
        if (value.isEmpty()) return

        viewModelScope.launch {
            val cam = cameraRepository.getById(camId) ?: return@launch
            cameraRepository.upsert(cam.copy(tapoCameraName = value))
            _pickerState.update {
                it?.copy(appliedFeedback = "Set Tapo name of ${cam.displayName} to \"$value\"")
            }
        }
    }

    fun applyAsAlias() {
        val picker = _pickerState.value ?: return
        val camId = picker.targetCameraId ?: return
        val value = picker.selectedText.trim()
        if (value.isEmpty()) return

        viewModelScope.launch {
            val cam = cameraRepository.getById(camId) ?: return@launch
            val nextAliases = (cam.tapoAliases + value).distinct()
            cameraRepository.upsert(cam.copy(tapoAliases = nextAliases))
            _pickerState.update {
                it?.copy(appliedFeedback = "Added alias \"$value\" to ${cam.displayName}")
            }
        }
    }

    fun applyAsCryKeyword() {
        val picker = _pickerState.value ?: return
        val camId = picker.targetCameraId ?: return
        val value = picker.selectedText.trim()
        if (value.isEmpty()) return

        viewModelScope.launch {
            val cam = cameraRepository.getById(camId) ?: return@launch
            val nextKeywords = (cam.tapoKeywords + value).distinct()
            cameraRepository.upsert(cam.copy(tapoKeywords = nextKeywords))
            _pickerState.update {
                it?.copy(appliedFeedback = "Added cry phrase \"$value\" to ${cam.displayName}")
            }
        }
    }

    companion object {
        fun extractNotificationChips(entry: AlertLogEntry): List<NotificationTextChip> {
            val chips = mutableListOf<NotificationTextChip>()
            entry.rawTitle?.takeIf { it.isNotBlank() }?.let {
                chips += NotificationTextChip("Title", it)
            }
            entry.rawText?.takeIf { it.isNotBlank() }?.let {
                chips += NotificationTextChip("Message", it)
            }
            entry.rawBigText?.takeIf { it.isNotBlank() && it != entry.rawText }?.let {
                chips += NotificationTextChip("Expanded", it)
            }
            entry.rawSubText?.takeIf { it.isNotBlank() }?.let {
                chips += NotificationTextChip("Subtext", it)
            }
            entry.rawTextLinesJson?.takeIf { it.isNotBlank() }?.let { rawJson ->
                runCatching {
                    val arr = JSONArray(rawJson)
                    for (i in 0 until arr.length()) {
                        val line = arr.optString(i)
                        if (line.isNotBlank()) {
                            chips += NotificationTextChip("Line ${i + 1}", line)
                        }
                    }
                }
            }
            return chips
        }

        fun plainEnglishOutcome(outcome: AlertOutcome): String = when (outcome) {
            AlertOutcome.WOKE_SCREEN -> "Woke screen"
            AlertOutcome.REFRESHED_WAKE_FULLSCREEN -> "Refreshed wake (Full-screen)"
            AlertOutcome.REFRESHED_WAKE_SPLIT -> "Refreshed wake (Split view)"
            AlertOutcome.SWITCHED_MULTI_CAMERA_SPLIT -> "Switched to Split view"
            AlertOutcome.MANUAL_MODE_ALERT_FOCUS -> "Focused in live view"
            AlertOutcome.SUPPRESSED_SETTINGS_GUARD -> "Paused (editing)"
            AlertOutcome.SUPPRESSED_SCHEDULE_INACTIVE -> "Outside schedule"
            AlertOutcome.SUPPRESSED_CAMERA_DISABLED -> "Camera disabled"
            AlertOutcome.SUPPRESSED_DEBOUNCE -> "Skipped (cooldown)"
            AlertOutcome.UNMATCHED_TAPO_NOTIFICATION -> "Unmatched Tapo notification"
        }
    }

    class Factory(
        private val alertLogRepository: AlertLogRepository,
        private val cameraRepository: CameraRepository,
        private val tapoNotificationMatcher: TapoNotificationMatcher
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AlertLogViewModel(
                alertLogRepository = alertLogRepository,
                cameraRepository = cameraRepository,
                tapoNotificationMatcher = tapoNotificationMatcher
            ) as T
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.babycam.core.alerts.ScheduleEvaluator
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.ScheduleRepository
import com.babycam.core.model.TriggerType
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CoverageMode { CRY, MOTION, BOTH }

data class CoverageSegment(
    val startMin: Int,
    val endMin: Int,
    val mode: CoverageMode,
    val scheduleId: String? = null
)

data class DayCoverageRow(
    val dayOfWeek: DayOfWeek,
    val segments: List<CoverageSegment>
)

data class ScheduleDraft(
    val scheduleId: String? = null,
    val cameraId: String = "",
    val name: String = "",
    val enabled: Boolean = true,
    val activeDays: Set<DayOfWeek> = setOf(
        DayOfWeek.SUNDAY,
        DayOfWeek.MONDAY,
        DayOfWeek.TUESDAY,
        DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY
    ),
    val startTime: LocalTime = LocalTime.of(20, 30),
    val endTime: LocalTime = LocalTime.of(7, 0),
    val isAllDay: Boolean = false,
    val triggers: Set<TriggerType> = setOf(TriggerType.TAPO_BABY_CRY),
    val validationError: String? = null
)

data class SchedulesUiState(
    val cameras: List<CameraConfig> = emptyList(),
    val selectedCameraId: String? = null,
    val selectedCameraSchedules: List<CameraSchedule> = emptyList(),
    val weeklyCoverage: List<DayCoverageRow> = emptyList(),
    val armedNowSummary: String = "Not armed right now",
    val isArmedNow: Boolean = false,
    val todayDayOfWeek: DayOfWeek = DayOfWeek.MONDAY,
    val nowMinutesOfDay: Int = 0,
    val nowDisplayLabel: String = "",
    val editorDraft: ScheduleDraft? = null
)

class SchedulesViewModel(
    initialCameraId: String?,
    private val cameraRepository: CameraRepository,
    private val scheduleRepository: ScheduleRepository,
    private val scheduleEvaluator: ScheduleEvaluator,
    private val clockProvider: ClockProvider
) : ViewModel() {

    private val _selectedCameraId = MutableStateFlow(initialCameraId)
    private val _editorDraft = MutableStateFlow<ScheduleDraft?>(null)

    val uiState: StateFlow<SchedulesUiState> = combine(
        cameraRepository.cameras,
        scheduleRepository.schedules,
        _selectedCameraId,
        _editorDraft
    ) { cameras, schedules, selectedId, draft ->
        val sortedCameras = cameras.sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id })
        val resolvedCameraId = selectedId?.takeIf { id -> sortedCameras.any { it.id == id } }
            ?: sortedCameras.firstOrNull()?.id

        val camSchedules = schedules
            .filter { it.cameraId == resolvedCameraId }
            .sortedBy { it.id }

        val now = clockProvider.now()
        val zoneId = clockProvider.zoneId()
        val zonedNow = now.atZone(zoneId)
        val today = zonedNow.dayOfWeek
        val nowTime = zonedNow.toLocalTime()
        val nowMin = nowTime.hour * 60 + nowTime.minute

        val activeNowSchedules = camSchedules.filter { scheduleEvaluator.isScheduleActiveAt(it, now, zoneId) }
        val activeTriggers = activeNowSchedules.flatMap { it.triggers }.toSet()
        val armedNowSummary = when {
            activeNowSchedules.isEmpty() -> "Not armed right now"
            TriggerType.TAPO_BABY_CRY in activeTriggers && TriggerType.ONVIF_MOTION in activeTriggers ->
                "Armed now: Baby Cry & Motion"
            TriggerType.TAPO_BABY_CRY in activeTriggers ->
                "Armed now: Baby Cry"
            else -> "Armed now: Camera Motion"
        }

        val weeklyCoverage = buildWeeklyCoverage(camSchedules)

        SchedulesUiState(
            cameras = sortedCameras,
            selectedCameraId = resolvedCameraId,
            selectedCameraSchedules = camSchedules,
            weeklyCoverage = weeklyCoverage,
            armedNowSummary = armedNowSummary,
            isArmedNow = activeNowSchedules.isNotEmpty(),
            todayDayOfWeek = today,
            nowMinutesOfDay = nowMin,
            nowDisplayLabel = "${today.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} ${TIME_FMT.format(nowTime)}",
            editorDraft = draft
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SchedulesUiState()
    )

    fun selectCamera(cameraId: String) {
        _selectedCameraId.value = cameraId
    }

    fun toggleScheduleEnabled(scheduleId: String, enabled: Boolean) {
        viewModelScope.launch {
            scheduleRepository.setEnabled(scheduleId, enabled)
        }
    }

    fun openNewSchedule(
        defaultStartTime: LocalTime = LocalTime.of(20, 30),
        defaultEndTime: LocalTime = LocalTime.of(7, 0),
        defaultDay: DayOfWeek? = null
    ) {
        val camId = uiState.value.selectedCameraId ?: return
        _editorDraft.value = ScheduleDraft(
            scheduleId = null,
            cameraId = camId,
            name = "",
            enabled = true,
            activeDays = if (defaultDay != null) {
                setOf(defaultDay)
            } else {
                setOf(
                    DayOfWeek.SUNDAY,
                    DayOfWeek.MONDAY,
                    DayOfWeek.TUESDAY,
                    DayOfWeek.WEDNESDAY,
                    DayOfWeek.THURSDAY
                )
            },
            startTime = defaultStartTime,
            endTime = defaultEndTime,
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
    }

    fun openEditSchedule(schedule: CameraSchedule) {
        _editorDraft.value = ScheduleDraft(
            scheduleId = schedule.id,
            cameraId = schedule.cameraId,
            name = schedule.name,
            enabled = schedule.enabled,
            activeDays = schedule.activeDays,
            startTime = schedule.startTime,
            endTime = schedule.endTime,
            isAllDay = schedule.isAllDay,
            triggers = schedule.triggers
        )
    }

    fun openScheduleById(scheduleId: String) {
        val found = uiState.value.selectedCameraSchedules.firstOrNull { it.id == scheduleId } ?: return
        openEditSchedule(found)
    }

    fun dismissEditor() {
        _editorDraft.value = null
    }

    fun updateDraft(transform: (ScheduleDraft) -> ScheduleDraft) {
        _editorDraft.update { current -> current?.let { transform(it).copy(validationError = null) } }
    }

    fun saveDraft() {
        val draft = _editorDraft.value ?: return
        val name = draft.name.trim()
        if (name.isBlank()) {
            _editorDraft.update { it?.copy(validationError = "Schedule name is required") }
            return
        }
        if (draft.activeDays.isEmpty()) {
            _editorDraft.update { it?.copy(validationError = "Select at least one day of the week") }
            return
        }
        if (draft.triggers.isEmpty()) {
            _editorDraft.update { it?.copy(validationError = "Select at least one trigger (Baby Cry or Motion)") }
            return
        }
        if (!draft.isAllDay && draft.startTime == draft.endTime) {
            _editorDraft.update {
                it?.copy(validationError = "Start and end times cannot be identical unless All-Day is enabled")
            }
            return
        }

        val schedule = CameraSchedule(
            id = draft.scheduleId ?: "sched_${UUID.randomUUID().toString().take(8)}",
            cameraId = draft.cameraId,
            name = name,
            enabled = draft.enabled,
            activeDays = draft.activeDays,
            startTime = draft.startTime,
            endTime = draft.endTime,
            isAllDay = draft.isAllDay,
            triggers = draft.triggers
        )
        if (!schedule.isStructurallyValid()) {
            _editorDraft.update { it?.copy(validationError = "Schedule configuration is invalid") }
            return
        }

        viewModelScope.launch {
            scheduleRepository.upsert(schedule)
            _editorDraft.value = null
        }
    }

    fun deleteSchedule(scheduleId: String) {
        viewModelScope.launch {
            scheduleRepository.delete(scheduleId)
            if (_editorDraft.value?.scheduleId == scheduleId) {
                _editorDraft.value = null
            }
        }
    }

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

        fun buildWeeklyCoverage(schedules: List<CameraSchedule>): List<DayCoverageRow> {
            val enabledSchedules = schedules.filter { it.enabled && it.isStructurallyValid() }
            val spansByDay = DayOfWeek.entries.associateWith { mutableListOf<RawSpan>() }

            for (sched in enabledSchedules) {
                val hasCry = TriggerType.TAPO_BABY_CRY in sched.triggers
                val hasMotion = TriggerType.ONVIF_MOTION in sched.triggers
                val startMin = sched.startTime.hour * 60 + sched.startTime.minute
                val endMin = sched.endTime.hour * 60 + sched.endTime.minute

                for (day in sched.activeDays) {
                    when {
                        sched.isAllDay -> {
                            spansByDay.getValue(day).add(RawSpan(0, 1440, hasCry, hasMotion, sched.id))
                        }
                        startMin < endMin -> {
                            spansByDay.getValue(day).add(RawSpan(startMin, endMin, hasCry, hasMotion, sched.id))
                        }
                        else -> {
                            spansByDay.getValue(day).add(RawSpan(startMin, 1440, hasCry, hasMotion, sched.id))
                            if (endMin > 0) {
                                val nextDay = day.plus(1L)
                                spansByDay.getValue(nextDay).add(RawSpan(0, endMin, hasCry, hasMotion, sched.id))
                            }
                        }
                    }
                }
            }

            return DayOfWeek.entries.map { day ->
                DayCoverageRow(
                    dayOfWeek = day,
                    segments = mergeSpans(spansByDay.getValue(day))
                )
            }
        }

        private fun mergeSpans(spans: List<RawSpan>): List<CoverageSegment> {
            if (spans.isEmpty()) return emptyList()
            val boundaries = spans.flatMap { listOf(it.startMin, it.endMin) }.distinct().sorted()
            val result = mutableListOf<CoverageSegment>()
            for (i in 0 until boundaries.lastIndex) {
                val a = boundaries[i]
                val b = boundaries[i + 1]
                if (a >= b) continue
                val covering = spans.filter { it.startMin <= a && it.endMin >= b }
                if (covering.isEmpty()) continue
                val cry = covering.any { it.hasCry }
                val motion = covering.any { it.hasMotion }
                val mode = when {
                    cry && motion -> CoverageMode.BOTH
                    cry -> CoverageMode.CRY
                    else -> CoverageMode.MOTION
                }
                val schedId = covering.first().scheduleId
                val prev = result.lastOrNull()
                if (prev != null && prev.endMin == a && prev.mode == mode && prev.scheduleId == schedId) {
                    result[result.lastIndex] = prev.copy(endMin = b)
                } else {
                    result.add(CoverageSegment(a, b, mode, schedId))
                }
            }
            return result
        }

        private data class RawSpan(
            val startMin: Int,
            val endMin: Int,
            val hasCry: Boolean,
            val hasMotion: Boolean,
            val scheduleId: String
        )
    }

    class Factory(
        private val initialCameraId: String?,
        private val cameraRepository: CameraRepository,
        private val scheduleRepository: ScheduleRepository,
        private val scheduleEvaluator: ScheduleEvaluator,
        private val clockProvider: ClockProvider
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SchedulesViewModel(
                initialCameraId = initialCameraId,
                cameraRepository = cameraRepository,
                scheduleRepository = scheduleRepository,
                scheduleEvaluator = scheduleEvaluator,
                clockProvider = clockProvider
            ) as T
    }
}

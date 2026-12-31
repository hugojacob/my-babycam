/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.TriggerType
import com.babycam.ui.components.GuardTopAppBar
import com.babycam.ui.components.InfoIconButton
import com.babycam.ui.components.InfoTooltipBottomSheet
import com.babycam.ui.components.InfoTooltipContent
import com.babycam.ui.components.LabelWithInfo
import com.babycam.ui.theme.AlertRed
import com.babycam.ui.theme.StatusAmber
import com.babycam.ui.theme.StatusGreen
import com.babycam.ui.viewmodels.CoverageMode
import com.babycam.ui.viewmodels.ScheduleDraft
import com.babycam.ui.viewmodels.SchedulesUiState
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchedulesScreen(
    uiState: SchedulesUiState,
    onBack: () -> Unit,
    onSelectCamera: (String) -> Unit,
    onToggleSchedule: (String, Boolean) -> Unit,
    onOpenNewSchedule: (LocalTime, LocalTime, DayOfWeek?) -> Unit,
    onOpenEditSchedule: (CameraSchedule) -> Unit,
    onOpenScheduleById: (String) -> Unit,
    onDismissEditor: () -> Unit,
    onUpdateDraft: ((ScheduleDraft) -> ScheduleDraft) -> Unit,
    onSaveDraft: () -> Unit,
    onDeleteSchedule: (String) -> Unit,
    onNavigateAddCamera: () -> Unit
) {
    var activeTooltip by remember { mutableStateOf<InfoTooltipContent?>(null) }

    InfoTooltipBottomSheet(
        tooltip = activeTooltip,
        onDismiss = { activeTooltip = null }
    )

    uiState.editorDraft?.let { draft ->
        ScheduleEditorBottomSheet(
            draft = draft,
            onUpdateDraft = onUpdateDraft,
            onSave = onSaveDraft,
            onDelete = { draft.scheduleId?.let(onDeleteSchedule) },
            onDismiss = onDismissEditor,
            onShowTooltip = { activeTooltip = it }
        )
    }

    val cryColor = MaterialTheme.colorScheme.primary
    val motionColor = StatusAmber
    val bothColor = StatusGreen
    val trackBg = MaterialTheme.colorScheme.surface
    val guideColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            GuardTopAppBar(
                title = "Schedules",
                onBack = onBack
            )
        }
    ) { innerPadding ->
        if (uiState.cameras.isEmpty()) {
            Column(
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp)
            ) {
                Text("Add a camera before creating schedules.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Button(onClick = onNavigateAddCamera) {
                    Text("Add Camera")
                }
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("schedules_screen")
        ) {
            val selectedIdx = uiState.cameras.indexOfFirst { it.id == uiState.selectedCameraId }.coerceAtLeast(0)
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIdx,
                edgePadding = 12.dp,
                containerColor = MaterialTheme.colorScheme.surfaceContainer
            ) {
                uiState.cameras.forEachIndexed { idx, cam ->
                    Tab(
                        selected = idx == selectedIdx,
                        onClick = { onSelectCamera(cam.id) },
                        text = { Text(cam.displayName, maxLines = 1) }
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                // 7-Day × 24h Weekly Coverage Strip
                ElevatedCard(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("weekly_coverage_strip")
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(
                                            color = if (uiState.isArmedNow) StatusGreen else MaterialTheme.colorScheme.outline,
                                            shape = CircleShape
                                        )
                                )
                                Text(
                                    text = uiState.armedNowSummary,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.testTag("armed_now_header")
                                )
                            }
                            InfoIconButton(
                                contentDescription = "Weekly coverage strip info",
                                onClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "7-Day Weekly Coverage Strip",
                                        description = "Shows when alerts are armed across the entire week. Overnight schedules wrap cleanly onto the next morning. Tap any colored bar to edit it, or tap an empty gap to add coverage."
                                    )
                                }
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 36.dp)
                        ) {
                            listOf("00", "06", "12", "18", "24").forEach { hr ->
                                Text(
                                    text = hr,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        val nowFraction = uiState.nowMinutesOfDay / 1440f
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            uiState.weeklyCoverage.forEach { dayRow ->
                                val isToday = dayRow.dayOfWeek == uiState.todayDayOfWeek
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = dayRow.dayOfWeek.name.take(3).lowercase()
                                            .replaceFirstChar { it.uppercase() },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isToday) cryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(28.dp)
                                    )
                                    Canvas(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(16.dp)
                                            .pointerInput(dayRow) {
                                                detectTapGestures { offset ->
                                                    val tappedMin = ((offset.x / size.width.coerceAtLeast(1)) * 1440f)
                                                        .toInt()
                                                        .coerceIn(0, 1439)
                                                    val hitSegment = dayRow.segments.firstOrNull { seg ->
                                                        tappedMin in seg.startMin until seg.endMin
                                                    }
                                                    val schedId = hitSegment?.scheduleId
                                                    if (schedId != null) {
                                                        onOpenScheduleById(schedId)
                                                    } else {
                                                        val startHour = (tappedMin / 60).coerceIn(0, 23)
                                                        val endHour = (startHour + 2) % 24
                                                        onOpenNewSchedule(
                                                            LocalTime.of(startHour, 0),
                                                            LocalTime.of(endHour, 0),
                                                            dayRow.dayOfWeek
                                                        )
                                                    }
                                                }
                                            }
                                    ) {
                                        val w = size.width
                                        val h = size.height
                                        drawRoundRect(
                                            color = trackBg,
                                            cornerRadius = CornerRadius(4.dp.toPx())
                                        )
                                        listOf(0.25f, 0.50f, 0.75f).forEach { f ->
                                            drawLine(
                                                color = guideColor,
                                                start = Offset(w * f, 0f),
                                                end = Offset(w * f, h),
                                                strokeWidth = 1f
                                            )
                                        }
                                        dayRow.segments.forEach { seg ->
                                            val x0 = (seg.startMin / 1440f) * w
                                            val x1 = (seg.endMin / 1440f) * w
                                            val c = when (seg.mode) {
                                                CoverageMode.CRY -> cryColor
                                                CoverageMode.MOTION -> motionColor
                                                CoverageMode.BOTH -> bothColor
                                            }
                                            drawRoundRect(
                                                color = c,
                                                topLeft = Offset(x0, 1f),
                                                size = Size((x1 - x0).coerceAtLeast(2f), h - 2f),
                                                cornerRadius = CornerRadius(3.dp.toPx())
                                            )
                                        }
                                        val nowX = nowFraction * w
                                        drawLine(
                                            color = if (isToday) AlertRed else AlertRed.copy(alpha = 0.30f),
                                            start = Offset(nowX, 0f),
                                            end = Offset(nowX, h),
                                            strokeWidth = if (isToday) 2.5f else 1f
                                        )
                                    }
                                }
                            }
                        }

                        HorizontalDivider()

                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                CoverageLegendDot("Cry", cryColor)
                                CoverageLegendDot("Motion", motionColor)
                                CoverageLegendDot("Both", bothColor)
                            }
                            Text(
                                text = "| Now (${uiState.nowDisplayLabel})",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Schedule List Header
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Room Schedules (${uiState.selectedCameraSchedules.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { onOpenNewSchedule(LocalTime.of(20, 30), LocalTime.of(7, 0), null) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("new_schedule_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New", style = MaterialTheme.typography.labelMedium)
                    }
                }

                if (uiState.selectedCameraSchedules.isEmpty()) {
                    OutlinedCard(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "No schedules yet. Tap New (or tap a day bar above) to arm Baby Cry or Motion wake-ups.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }

                uiState.selectedCameraSchedules.forEach { sched ->
                    OutlinedCard(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.outlinedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("schedule_card_${sched.id}")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    LabelWithInfo(
                                        label = sched.name,
                                        onInfoClick = {
                                            activeTooltip = InfoTooltipContent(
                                                title = sched.name,
                                                description = "Active days mark the START day of overnight schedules. For example, Sunday 20:30 → 07:00 covers Sunday night through Monday morning."
                                            )
                                        }
                                    )
                                    val timeDesc = when {
                                        sched.isAllDay -> "All day (24h)"
                                        sched.startTime > sched.endTime ->
                                            "${TIME_FMT.format(sched.startTime)} → ${TIME_FMT.format(sched.endTime)} (next morning)"
                                        else ->
                                            "${TIME_FMT.format(sched.startTime)} → ${TIME_FMT.format(sched.endTime)}"
                                    }
                                    Text(
                                        text = timeDesc,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                // E3: Simple On/Off switch ONLY (zero snooze/override)
                                Switch(
                                    checked = sched.enabled,
                                    onCheckedChange = { enabled -> onToggleSchedule(sched.id, enabled) },
                                    modifier = Modifier.testTag("schedule_switch_${sched.id}")
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                DayOfWeek.entries.forEach { day ->
                                    val active = day in sched.activeDays
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                        border = if (active) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                                    ) {
                                        Text(
                                            text = day.name.take(2).lowercase().replaceFirstChar { it.uppercase() },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (TriggerType.TAPO_BABY_CRY in sched.triggers) {
                                        AssistChip(onClick = {}, label = { Text("Baby cry (Tapo)", style = MaterialTheme.typography.labelSmall) })
                                    }
                                    if (TriggerType.ONVIF_MOTION in sched.triggers) {
                                        AssistChip(onClick = {}, label = { Text("Camera motion", style = MaterialTheme.typography.labelSmall) })
                                    }
                                }
                                TextButton(onClick = { onOpenEditSchedule(sched) }) {
                                    Text("Edit")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ScheduleEditorBottomSheet(
    draft: ScheduleDraft,
    onUpdateDraft: ((ScheduleDraft) -> ScheduleDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onShowTooltip: (InfoTooltipContent) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("schedule_editor_sheet")
        ) {
            Text(
                text = if (draft.scheduleId == null) "New Schedule" else "Edit Schedule",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            OutlinedTextField(
                value = draft.name,
                onValueChange = { text -> onUpdateDraft { it.copy(name = text) } },
                label = { Text("Schedule name") },
                placeholder = { Text("Weeknight Sleep") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("schedule_name_input")
            )

            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                LabelWithInfo(
                    label = "All day (24h)",
                    onInfoClick = {
                        onShowTooltip(
                            InfoTooltipContent(
                                title = "All day (24h)",
                                description = "Static 24-hour window on selected days (helpful for newborns). Turn off to choose specific start and end times."
                            )
                        )
                    }
                )
                Switch(
                    checked = draft.isAllDay,
                    onCheckedChange = { allDay -> onUpdateDraft { it.copy(isAllDay = allDay) } },
                    modifier = Modifier.testTag("schedule_all_day_switch")
                )
            }

            if (!draft.isAllDay) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TimeStepperCard(
                        label = "Start",
                        time = draft.startTime,
                        tagPrefix = "start_time",
                        onTimeChange = { newTime -> onUpdateDraft { it.copy(startTime = newTime) } },
                        modifier = Modifier.weight(1f)
                    )
                    TimeStepperCard(
                        label = "End",
                        time = draft.endTime,
                        tagPrefix = "end_time",
                        onTimeChange = { newTime -> onUpdateDraft { it.copy(endTime = newTime) } },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (draft.startTime > draft.endTime) {
                    Text(
                        text = "Overnight window: ends the next morning.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            LabelWithInfo(
                label = "Start days",
                onInfoClick = {
                    onShowTooltip(
                        InfoTooltipContent(
                            title = "Start days",
                            description = "Select the days when this schedule begins. Overnight windows stay active into the next morning automatically."
                        )
                    )
                }
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DayOfWeek.entries.forEach { day ->
                    val selected = day in draft.activeDays
                    FilterChip(
                        selected = selected,
                        onClick = {
                            onUpdateDraft { current ->
                                val nextDays = if (day in current.activeDays) {
                                    current.activeDays - day
                                } else {
                                    current.activeDays + day
                                }
                                current.copy(activeDays = nextDays)
                            }
                        },
                        label = { Text(day.name.take(3).lowercase().replaceFirstChar { it.uppercase() }) },
                        modifier = Modifier.testTag("day_chip_${day.name}")
                    )
                }
            }

            Text("Triggers", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = TriggerType.TAPO_BABY_CRY in draft.triggers,
                    onCheckedChange = { checked ->
                        onUpdateDraft { current ->
                            val next = if (checked) {
                                current.triggers + TriggerType.TAPO_BABY_CRY
                            } else {
                                current.triggers - TriggerType.TAPO_BABY_CRY
                            }
                            current.copy(triggers = next)
                        }
                    },
                    modifier = Modifier.testTag("trigger_cry_checkbox")
                )
                Text("Baby cry (Tapo notification)", style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = TriggerType.ONVIF_MOTION in draft.triggers,
                    onCheckedChange = { checked ->
                        onUpdateDraft { current ->
                            val next = if (checked) {
                                current.triggers + TriggerType.ONVIF_MOTION
                            } else {
                                current.triggers - TriggerType.ONVIF_MOTION
                            }
                            current.copy(triggers = next)
                        }
                    },
                    modifier = Modifier.testTag("trigger_motion_checkbox")
                )
                Text("Camera motion (ONVIF PullPoint)", style = MaterialTheme.typography.bodySmall)
            }

            draft.validationError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("schedule_validation_error")
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (draft.scheduleId != null) {
                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                Button(
                    onClick = onSave,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("save_schedule_button")
                ) {
                    Text("Save")
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun TimeStepperCard(
    label: String,
    time: LocalTime,
    tagPrefix: String,
    onTimeChange: (LocalTime) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedCard(shape = RoundedCornerShape(12.dp), modifier = modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(10.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = TIME_FMT.format(time),
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("${tagPrefix}_value")
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = { onTimeChange(time.minusMinutes(30)) },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("${tagPrefix}_minus")
                ) {
                    Text("-30m")
                }
                TextButton(
                    onClick = { onTimeChange(time.plusMinutes(30)) },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("${tagPrefix}_plus")
                ) {
                    Text("+30m")
                }
            }
        }
    }
}

@Composable
private fun CoverageLegendDot(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(color, RoundedCornerShape(2.dp))
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

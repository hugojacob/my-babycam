/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.TriggerType
import com.babycam.ui.components.GuardTopAppBar
import com.babycam.ui.theme.StatusAmber
import com.babycam.ui.theme.StatusGreen
import com.babycam.ui.viewmodels.AlertLogFilter
import com.babycam.ui.viewmodels.AlertLogUiState
import com.babycam.ui.viewmodels.AlertLogViewModel
import com.babycam.ui.viewmodels.TapoTextPickerState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun AlertLogScreen(
    uiState: AlertLogUiState,
    onBack: () -> Unit,
    onSelectFilter: (AlertLogFilter) -> Unit,
    onRequestClear: () -> Unit,
    onDismissClear: () -> Unit,
    onConfirmClear: () -> Unit,
    onOpenEntryPicker: (AlertLogEntry) -> Unit,
    onDismissPicker: () -> Unit,
    onSelectPickerText: (String) -> Unit,
    onSelectTargetCamera: (String) -> Unit,
    onApplyAsTapoName: () -> Unit,
    onApplyAsAlias: () -> Unit,
    onApplyAsCryKeyword: () -> Unit
) {
    if (uiState.showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = onDismissClear,
            title = { Text("Clear alert log?") },
            text = { Text("This permanently deletes all ${uiState.allEntriesCount} recorded alert log entries.") },
            confirmButton = {
                TextButton(
                    onClick = onConfirmClear,
                    modifier = Modifier.testTag("confirm_clear_log_button")
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissClear) {
                    Text("Cancel")
                }
            }
        )
    }

    uiState.pickerState?.let { picker ->
        TapoTextPickerBottomSheet(
            picker = picker,
            cameras = uiState.cameras,
            onDismiss = onDismissPicker,
            onSelectText = onSelectPickerText,
            onSelectCamera = onSelectTargetCamera,
            onApplyTapoName = onApplyAsTapoName,
            onApplyAlias = onApplyAsAlias,
            onApplyCryKeyword = onApplyAsCryKeyword
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            GuardTopAppBar(
                title = "Recent Alert Log",
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("alert_log_screen")
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    AlertLogFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = uiState.selectedFilter == filter,
                            onClick = { onSelectFilter(filter) },
                            label = { Text(filter.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("filter_${filter.name}")
                        )
                    }
                }
                TextButton(
                    onClick = onRequestClear,
                    enabled = uiState.allEntriesCount > 0,
                    modifier = Modifier.testTag("clear_log_button")
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            }

            Spacer(Modifier.height(6.dp))

            if (uiState.filteredEntries.isEmpty()) {
                ElevatedCard(
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No alert events recorded for this filter yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                val formatter = remember {
                    DateTimeFormatter.ofPattern("MMM dd HH:mm:ss").withZone(ZoneId.systemDefault())
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(uiState.filteredEntries, key = { it.id }) { entry ->
                        val hasTapoChips = entry.triggerType == TriggerType.TAPO_BABY_CRY &&
                            AlertLogViewModel.extractNotificationChips(entry).isNotEmpty()
                        val outcomeText = AlertLogViewModel.plainEnglishOutcome(entry.outcome)
                        val triggerLabel = if (entry.triggerType == TriggerType.TAPO_BABY_CRY) {
                            "Baby Cry (Tapo)"
                        } else {
                            "Camera Motion"
                        }

                        ElevatedCard(
                            onClick = { if (hasTapoChips) onOpenEntryPicker(entry) },
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.elevatedCardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("alert_log_row_${entry.id}")
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(12.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = entry.cameraNameSnapshot ?: "Unmatched notification",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = formatter.format(Instant.ofEpochMilli(entry.timestampMs)),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "$outcomeText · $triggerLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = entry.reasonDetail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (hasTapoChips) {
                                    Text(
                                        text = "Tap to inspect Tapo text & teach BabyCam",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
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
private fun TapoTextPickerBottomSheet(
    picker: TapoTextPickerState,
    cameras: List<CameraConfig>,
    onDismiss: () -> Unit,
    onSelectText: (String) -> Unit,
    onSelectCamera: (String) -> Unit,
    onApplyTapoName: () -> Unit,
    onApplyAlias: () -> Unit,
    onApplyCryKeyword: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .testTag("tapo_picker_sheet")
        ) {
            Text(
                text = "Pick Text from Tapo Notification",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Tap any field to teach BabyCam your camera name or cry phrase (Tapo notification stays untouched):",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                picker.chips.forEach { chip ->
                    FilterChip(
                        selected = picker.selectedText == chip.value,
                        onClick = { onSelectText(chip.value) },
                        label = { Text("${chip.sourceLabel}: ${chip.value}") },
                        modifier = Modifier.testTag("picker_chip_${chip.sourceLabel}")
                    )
                }
            }

            // Live Historical Match Preview + Over-matching Warning
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (picker.preview.warning != null) {
                    StatusAmber.copy(alpha = 0.16f)
                } else {
                    StatusGreen.copy(alpha = 0.14f)
                },
                border = BorderStroke(
                    1.dp,
                    if (picker.preview.warning != null) StatusAmber else StatusGreen
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("picker_preview_banner")
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(10.dp)
                ) {
                    Text(
                        text = picker.preview.warning
                            ?: "Matches ${picker.preview.matchCount} recent log entry/entries cleanly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (picker.preview.warning != null) StatusAmber else StatusGreen
                    )
                }
            }

            if (cameras.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "Apply to camera:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    cameras.forEach { cam ->
                        FilterChip(
                            selected = picker.targetCameraId == cam.id,
                            onClick = { onSelectCamera(cam.id) },
                            label = { Text(cam.displayName) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        onClick = onApplyTapoName,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Tapo Name", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onApplyAlias,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Add Alias", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(
                        onClick = onApplyCryKeyword,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("apply_cry_phrase_button")
                    ) {
                        Text("Cry Phrase", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            picker.appliedFeedback?.let { feedback ->
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = StatusGreen
                )
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

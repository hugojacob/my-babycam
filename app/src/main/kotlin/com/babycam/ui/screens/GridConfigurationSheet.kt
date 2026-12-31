/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.TileScaleMode
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.theme.StatusGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GridConfigurationSheet(
    currentConfig: FullscreenGridConfig,
    allCameras: List<CameraConfig>,
    activeAudioCameraId: String?,
    onDismiss: () -> Unit,
    onApply: (FullscreenGridConfig) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.testTag("grid_config_sheet")
    ) {
        GridConfigurationContent(
            currentConfig = currentConfig,
            allCameras = allCameras,
            activeAudioCameraId = activeAudioCameraId,
            onCancel = onDismiss,
            onApply = onApply
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GridConfigurationContent(
    currentConfig: FullscreenGridConfig,
    allCameras: List<CameraConfig>,
    activeAudioCameraId: String?,
    onCancel: () -> Unit,
    onApply: (FullscreenGridConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.screenWidthDp > configuration.screenHeightDp

    val enabledCameras = remember(allCameras) { allCameras.filter { it.enabled } }
    val enabledIdSet = remember(enabledCameras) { enabledCameras.mapTo(HashSet()) { it.id } }

    var draft by remember(currentConfig, enabledCameras) {
        val initial = if (currentConfig.slots.isEmpty()) {
            val autoSlots = List(FullscreenGridConfig.MAX_SLOTS) { idx ->
                GridSlotConfig(idx, enabledCameras.getOrNull(idx)?.id)
            }
            currentConfig.copy(slots = autoSlots)
        } else {
            currentConfig.normalized(enabledIdSet)
        }
        mutableStateOf(initial)
    }
    var selectedSlotIdx by remember { mutableIntStateOf(0) }
    var swapSourceIdx by remember { mutableStateOf<Int?>(null) }
    var autoExtraSlotCount by remember { mutableStateOf<Int?>(null) }

    val paddedSlots = draft.paddedSlotIds()
    val visibleSlotCount = computeDraftVisibleSlotCount(
        preset = draft.preset,
        paddedSlots = paddedSlots,
        enabledIdSet = enabledIdSet,
        autoExtraSlotCount = autoExtraSlotCount
    )
    val clampedSelectedIdx = selectedSlotIdx.coerceIn(0, visibleSlotCount - 1)
    val visibleAssignedCount = paddedSlots
        .take(visibleSlotCount)
        .count { it != null && it in enabledIdSet }

    fun onPresetSelected(preset: GridLayoutPreset) {
        draft = draft.copy(preset = preset)
        swapSourceIdx = null
        if (preset != GridLayoutPreset.AUTO) {
            autoExtraSlotCount = null
        }
        val nextVisible = computeDraftVisibleSlotCount(preset, draft.paddedSlotIds(), enabledIdSet, autoExtraSlotCount)
        if (selectedSlotIdx >= nextVisible) {
            selectedSlotIdx = (nextVisible - 1).coerceAtLeast(0)
        }
    }

    fun onAssignSlot(slotIndex: Int, cameraId: String?) {
        draft = draft.assignSlot(slotIndex, cameraId)
        selectedSlotIdx = slotIndex
        swapSourceIdx = null
    }

    fun onSwapWithNeighbor(slotIndex: Int, delta: Int) {
        val target = slotIndex + delta
        if (target !in 0 until visibleSlotCount) return
        draft = draft.swapSlots(slotIndex, target)
        selectedSlotIdx = target
        swapSourceIdx = null
    }

    fun onTapSlotCell(slotIndex: Int) {
        val pendingSwap = swapSourceIdx
        if (pendingSwap != null) {
            swapSourceIdx = null
            if (pendingSwap != slotIndex) {
                draft = draft.swapSlots(pendingSwap, slotIndex)
                selectedSlotIdx = slotIndex
                return
            }
        }
        selectedSlotIdx = slotIndex
    }

    fun onResetToAuto() {
        val autoSlots = List(FullscreenGridConfig.MAX_SLOTS) { idx ->
            GridSlotConfig(idx, enabledCameras.getOrNull(idx)?.id)
        }
        draft = FullscreenGridConfig(
            preset = GridLayoutPreset.AUTO,
            slots = autoSlots,
            tileScaleMode = TileScaleMode.FIT_LETTERBOX,
            preferImmersiveOnSplit = false
        )
        selectedSlotIdx = 0
        swapSourceIdx = null
        autoExtraSlotCount = null
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .testTag("grid_config_content")
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = if (isLandscape) 6.dp else 10.dp)
    ) {
        // Header
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Configure Camera Grid",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Tap any slot in the grid to assign or swap cameras",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "${enabledCameras.size} Enabled",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        Spacer(Modifier.height(if (isLandscape) 6.dp else 10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        Spacer(Modifier.height(if (isLandscape) 6.dp else 10.dp))

        if (isLandscape) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(0.44f)
                        .verticalScroll(rememberScrollState())
                ) {
                    GridOptionsControls(
                        draft = draft,
                        onSelectPreset = ::onPresetSelected,
                        onSelectScaleMode = { draft = draft.copy(tileScaleMode = it) },
                        onTogglePreferImmersive = { draft = draft.copy(preferImmersiveOnSplit = it) }
                    )
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(0.56f)
                        .verticalScroll(rememberScrollState())
                ) {
                    SpatialGridSlotEditorSection(
                        draft = draft,
                        paddedSlots = paddedSlots,
                        visibleSlotCount = visibleSlotCount,
                        selectedSlotIdx = clampedSelectedIdx,
                        swapSourceIdx = swapSourceIdx,
                        allCameras = allCameras,
                        enabledIdSet = enabledIdSet,
                        activeAudioCameraId = activeAudioCameraId,
                        isLandscape = true,
                        onAddAutoSlot = {
                            if (visibleSlotCount < FullscreenGridConfig.MAX_SLOTS) {
                                autoExtraSlotCount = visibleSlotCount + 1
                                selectedSlotIdx = visibleSlotCount
                                swapSourceIdx = null
                            }
                        },
                        onTapSlotCell = ::onTapSlotCell,
                        onToggleSwapSource = { idx ->
                            swapSourceIdx = if (swapSourceIdx == idx) null else idx
                            selectedSlotIdx = idx
                        },
                        onAssignSlot = ::onAssignSlot,
                        onSwapWithNeighbor = ::onSwapWithNeighbor
                    )
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
            ) {
                GridOptionsControls(
                    draft = draft,
                    onSelectPreset = ::onPresetSelected,
                    onSelectScaleMode = { draft = draft.copy(tileScaleMode = it) },
                    onTogglePreferImmersive = { draft = draft.copy(preferImmersiveOnSplit = it) }
                )

                SpatialGridSlotEditorSection(
                    draft = draft,
                    paddedSlots = paddedSlots,
                    visibleSlotCount = visibleSlotCount,
                    selectedSlotIdx = clampedSelectedIdx,
                    swapSourceIdx = swapSourceIdx,
                    allCameras = allCameras,
                    enabledIdSet = enabledIdSet,
                    activeAudioCameraId = activeAudioCameraId,
                    isLandscape = false,
                    onAddAutoSlot = {
                        if (visibleSlotCount < FullscreenGridConfig.MAX_SLOTS) {
                            autoExtraSlotCount = visibleSlotCount + 1
                            selectedSlotIdx = visibleSlotCount
                            swapSourceIdx = null
                        }
                    },
                    onTapSlotCell = ::onTapSlotCell,
                    onToggleSwapSource = { idx ->
                        swapSourceIdx = if (swapSourceIdx == idx) null else idx
                        selectedSlotIdx = idx
                    },
                    onAssignSlot = ::onAssignSlot,
                    onSwapWithNeighbor = ::onSwapWithNeighbor
                )
            }
        }

        Spacer(Modifier.height(if (isLandscape) 6.dp else 10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        Spacer(Modifier.height(6.dp))

        if (visibleAssignedCount == 0) {
            Text(
                text = "Assign at least 1 camera in the visible grid slots to apply",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .testTag("grid_config_validation_error")
            )
        }

        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            TextButton(
                onClick = ::onResetToAuto,
                modifier = Modifier.testTag("grid_config_reset_button")
            ) {
                Text("Reset to Auto")
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("grid_config_cancel_button")
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = { onApply(draft) },
                    enabled = visibleAssignedCount > 0,
                    modifier = Modifier.testTag("grid_config_apply_button")
                ) {
                    Text("Apply Layout")
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GridOptionsControls(
    draft: FullscreenGridConfig,
    onSelectPreset: (GridLayoutPreset) -> Unit,
    onSelectScaleMode: (TileScaleMode) -> Unit,
    onTogglePreferImmersive: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "GRID LAYOUT PRESET",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PresetChip("Auto", GridLayoutPreset.AUTO, draft.preset, onSelectPreset)
                PresetChip("1-Up (1×1)", GridLayoutPreset.SINGLE_1X1, draft.preset, onSelectPreset)
                PresetChip("2-Up (Split)", GridLayoutPreset.SPLIT_2, draft.preset, onSelectPreset)
                PresetChip("3-Up (1+2 Focus)", GridLayoutPreset.GRID_3_FOCUS, draft.preset, onSelectPreset)
                PresetChip("4-Up (2×2)", GridLayoutPreset.GRID_2X2, draft.preset, onSelectPreset)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "TILE SCALING MODE",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = draft.tileScaleMode == TileScaleMode.FIT_LETTERBOX,
                    onClick = { onSelectScaleMode(TileScaleMode.FIT_LETTERBOX) },
                    label = { Text("Fit 16:9 (Full FOV)", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("scale_mode_fit")
                )
                FilterChip(
                    selected = draft.tileScaleMode == TileScaleMode.FILL_CROP,
                    onClick = { onSelectScaleMode(TileScaleMode.FILL_CROP) },
                    label = { Text("Fill / Crop", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("scale_mode_fill")
                )
            }
        }

        Surface(
            onClick = { onTogglePreferImmersive(!draft.preferImmersiveOnSplit) },
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Checkbox(
                    checked = draft.preferImmersiveOnSplit,
                    onCheckedChange = onTogglePreferImmersive,
                    modifier = Modifier.testTag("prefer_immersive_checkbox")
                )
                Text(
                    text = "Open Split-Screen directly in Fullscreen Grid",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // E3 Safety Notice
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f))
        ) {
            Text(
                text = "Unassigned cameras stay armed for cry & motion alerts in the background and will auto-pin if an alert triggers.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }
    }
}

@Composable
private fun PresetChip(
    label: String,
    preset: GridLayoutPreset,
    selectedPreset: GridLayoutPreset,
    onSelect: (GridLayoutPreset) -> Unit
) {
    FilterChip(
        selected = preset == selectedPreset,
        onClick = { onSelect(preset) },
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
        ),
        modifier = Modifier.testTag("preset_chip_${preset.name}")
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpatialGridSlotEditorSection(
    draft: FullscreenGridConfig,
    paddedSlots: List<String?>,
    visibleSlotCount: Int,
    selectedSlotIdx: Int,
    swapSourceIdx: Int?,
    allCameras: List<CameraConfig>,
    enabledIdSet: Set<String>,
    activeAudioCameraId: String?,
    isLandscape: Boolean,
    onAddAutoSlot: () -> Unit,
    onTapSlotCell: (Int) -> Unit,
    onToggleSwapSource: (Int) -> Unit,
    onAssignSlot: (Int, String?) -> Unit,
    onSwapWithNeighbor: (Int, Int) -> Unit
) {
    val camerasById = remember(allCameras) { allCameras.associateBy { it.id } }

    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "GRID PREVIEW & SLOTS (${if (isLandscape) "LANDSCAPE" else "PORTRAIT"} · $visibleSlotCount ${if (visibleSlotCount == 1) "SLOT" else "SLOTS"})",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        if (draft.preset == GridLayoutPreset.AUTO && visibleSlotCount < FullscreenGridConfig.MAX_SLOTS) {
            Surface(
                onClick = onAddAutoSlot,
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.testTag("grid_config_add_slot_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(13.dp))
                    Text("Slot", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }

    // Interactive Spatial Preview Grid showing Slot 1..N directly inside the grid itself
    val frameHeight = if (isLandscape) 144.dp else 188.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(frameHeight)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF05080A))
            .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .padding(4.dp)
            .testTag("grid_config_spatial_preview")
    ) {
        val previewGap = 4.dp
        val renderCell: @Composable (Int, Boolean) -> Unit = { idx, showCenterMeta ->
            val camId = paddedSlots.getOrNull(idx)
            val cam = camId?.takeIf { it in enabledIdSet }?.let { camerasById[it] }
            SpatialSlotCell(
                slotIndex = idx,
                isPrimary = idx == 0 && visibleSlotCount == 3,
                camera = cam,
                allCameras = allCameras,
                paddedSlots = paddedSlots,
                enabledIdSet = enabledIdSet,
                isSelected = idx == selectedSlotIdx,
                isSwapSource = swapSourceIdx == idx,
                swapSourceIdx = swapSourceIdx,
                isActiveAudio = cam != null && cam.id == activeAudioCameraId,
                canSwap = visibleSlotCount > 1,
                tileScaleMode = draft.tileScaleMode,
                showCenterMeta = showCenterMeta,
                onTapCell = { onTapSlotCell(idx) },
                onToggleSwap = { onToggleSwapSource(idx) },
                onAssignCamera = { newId -> onAssignSlot(idx, newId) }
            )
        }

        when (visibleSlotCount) {
            1 -> Box(Modifier.fillMaxSize()) { renderCell(0, true) }
            2 -> if (isLandscape) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(previewGap),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(0, true) }
                    Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(1, true) }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(previewGap),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { renderCell(0, false) }
                    Box(Modifier.weight(1f).fillMaxWidth()) { renderCell(1, false) }
                }
            }
            3 -> if (isLandscape) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(previewGap),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(Modifier.weight(0.60f).fillMaxHeight()) { renderCell(0, true) }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(previewGap),
                        modifier = Modifier.weight(0.40f).fillMaxHeight()
                    ) {
                        Box(Modifier.weight(1f).fillMaxWidth()) { renderCell(1, false) }
                        Box(Modifier.weight(1f).fillMaxWidth()) { renderCell(2, false) }
                    }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(previewGap),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(Modifier.weight(0.55f).fillMaxWidth()) { renderCell(0, false) }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(previewGap),
                        modifier = Modifier.weight(0.45f).fillMaxWidth()
                    ) {
                        Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(1, false) }
                        Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(2, false) }
                    }
                }
            }
            else -> Column(
                verticalArrangement = Arrangement.spacedBy(previewGap),
                modifier = Modifier.fillMaxSize()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(previewGap),
                    modifier = Modifier.weight(1f).fillMaxWidth()
                ) {
                    Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(0, false) }
                    Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(1, false) }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(previewGap),
                    modifier = Modifier.weight(1f).fillMaxWidth()
                ) {
                    Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(2, false) }
                    Box(Modifier.weight(1f).fillMaxHeight()) { renderCell(3, false) }
                }
            }
        }
    }

    // Compact Selected-Slot Quick Assign & Accessible Reorder Bar
    val selectedCamId = paddedSlots.getOrNull(selectedSlotIdx)
    val selectedIsPrimary = selectedSlotIdx == 0 && visibleSlotCount == 3
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("grid_config_quick_assign_bar")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Editing Slot ${selectedSlotIdx + 1}${if (selectedIsPrimary) " (Primary)" else ""}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                if (visibleSlotCount > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Surface(
                            onClick = { onSwapWithNeighbor(selectedSlotIdx, -1) },
                            enabled = selectedSlotIdx > 0,
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.testTag("grid_slot_swap_prev")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Swap with previous slot",
                                modifier = Modifier.padding(4.dp).size(14.dp)
                            )
                        }
                        Surface(
                            onClick = { onSwapWithNeighbor(selectedSlotIdx, 1) },
                            enabled = selectedSlotIdx < visibleSlotCount - 1,
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.testTag("grid_slot_swap_next")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = "Swap with next slot",
                                modifier = Modifier.padding(4.dp).size(14.dp)
                            )
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (cam in allCameras) {
                    val isEnabled = cam.id in enabledIdSet
                    val otherIdx = paddedSlots.indexOf(cam.id)
                    val isHere = selectedCamId == cam.id
                    val suffix = when {
                        !isEnabled -> " (Off)"
                        !isHere && otherIdx != -1 -> " · S${otherIdx + 1} ⇄"
                        else -> ""
                    }
                    Surface(
                        onClick = { onAssignSlot(selectedSlotIdx, cam.id) },
                        enabled = isEnabled,
                        shape = RoundedCornerShape(999.dp),
                        color = if (isHere) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.background
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isHere) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier.testTag("quick_assign_cam_${cam.id}")
                    ) {
                        Text(
                            text = "${cam.displayName}$suffix",
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                !isEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                isHere -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onBackground
                            },
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }

                Surface(
                    onClick = { onAssignSlot(selectedSlotIdx, null) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (selectedCamId == null) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.background
                    },
                    border = BorderStroke(
                        1.dp,
                        if (selectedCamId == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier.testTag("quick_assign_empty")
                ) {
                    Text(
                        text = "Empty",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selectedCamId == null) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SpatialSlotCell(
    slotIndex: Int,
    isPrimary: Boolean,
    camera: CameraConfig?,
    allCameras: List<CameraConfig>,
    paddedSlots: List<String?>,
    enabledIdSet: Set<String>,
    isSelected: Boolean,
    isSwapSource: Boolean,
    swapSourceIdx: Int?,
    isActiveAudio: Boolean,
    canSwap: Boolean,
    tileScaleMode: TileScaleMode,
    showCenterMeta: Boolean,
    onTapCell: () -> Unit,
    onToggleSwap: () -> Unit,
    onAssignCamera: (String?) -> Unit
) {
    var dropdownExpanded by remember { mutableStateOf(false) }
    val isSwapTarget = swapSourceIdx != null && swapSourceIdx != slotIndex

    val cellBorderColor = when {
        isSwapSource -> MaterialTheme.colorScheme.tertiary
        isSelected -> MaterialTheme.colorScheme.primary
        isSwapTarget -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f)
        camera == null -> MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.outline
    }

    val cellBg = if (camera == null) Color(0xFF0D1114) else Color(0xFF0F1913)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(8.dp))
            .background(cellBg)
            .border(
                width = if (isSelected || isSwapSource) 2.dp else 1.dp,
                color = cellBorderColor,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onTapCell)
            .padding(6.dp)
            .testTag("grid_slot_cell_$slotIndex")
    ) {
        Column(
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxSize()
        ) {
            // Top row inside cell: Slot N badge + optional Audio icon + Swap toggle
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (camera != null) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                ) {
                    Text(
                        text = "Slot ${slotIndex + 1}${if (isPrimary) " · Primary" else ""}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (camera != null) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isActiveAudio) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = StatusGreen.copy(alpha = 0.90f)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Active audio",
                                tint = Color.White,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp).size(11.dp)
                            )
                        }
                    }
                    if (canSwap) {
                        Surface(
                            onClick = onToggleSwap,
                            shape = RoundedCornerShape(6.dp),
                            color = if (isSwapSource) {
                                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.25f)
                            } else {
                                Color(0xCC0D1114)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isSwapSource) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier.testTag("grid_slot_swap_btn_$slotIndex")
                        ) {
                            Icon(
                                Icons.Rounded.SwapHoriz,
                                contentDescription = "Swap Slot ${slotIndex + 1}",
                                tint = if (isSwapSource) MaterialTheme.colorScheme.tertiary else Color.White,
                                modifier = Modifier.padding(3.dp).size(13.dp)
                            )
                        }
                    }
                }
            }

            if (showCenterMeta) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = camera?.displayName ?: "Empty Slot",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (camera != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            isSwapTarget -> "Tap to swap w/ Slot ${swapSourceIdx + 1}"
                            camera != null -> if (tileScaleMode == TileScaleMode.FIT_LETTERBOX) "Fit 16:9" else "Fill / Crop"
                            else -> "Tap to assign"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSwapTarget) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Bottom inline camera selector inside the cell (completes tap-to-swap if swap mode is active)
            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    onClick = {
                        if (isSwapTarget) {
                            onTapCell()
                        } else {
                            dropdownExpanded = true
                        }
                    },
                    shape = RoundedCornerShape(6.dp),
                    color = if (isSwapTarget) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                    } else {
                        Color(0xE60D1114)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isSwapTarget) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("grid_slot_picker_$slotIndex")
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (isSwapTarget) {
                                "Swap w/ Slot ${swapSourceIdx + 1}"
                            } else {
                                camera?.displayName ?: "Empty Slot"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSwapTarget) MaterialTheme.colorScheme.onSecondaryContainer else Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (isSwapTarget) Icons.Rounded.SwapHoriz else Icons.Rounded.ArrowDropDown,
                            contentDescription = "Select camera for Slot ${slotIndex + 1}",
                            tint = if (isSwapTarget) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Empty Slot") },
                        onClick = {
                            dropdownExpanded = false
                            onAssignCamera(null)
                        }
                    )
                    for (cam in allCameras) {
                        val isEnabled = cam.id in enabledIdSet
                        val otherIdx = paddedSlots.indexOf(cam.id)
                        val label = when {
                            !isEnabled -> "${cam.displayName} (Disabled · E3)"
                            otherIdx != -1 && otherIdx != slotIndex -> "${cam.displayName} (Slot ${otherIdx + 1} ⇄)"
                            else -> cam.displayName
                        }
                        DropdownMenuItem(
                            text = { Text(label) },
                            enabled = isEnabled,
                            onClick = {
                                dropdownExpanded = false
                                onAssignCamera(cam.id)
                            }
                        )
                    }
                }
            }
        }
    }
}

internal fun computeDraftVisibleSlotCount(
    preset: GridLayoutPreset,
    paddedSlots: List<String?>,
    enabledIdSet: Set<String>,
    autoExtraSlotCount: Int?
): Int = when (preset) {
    GridLayoutPreset.SINGLE_1X1 -> 1
    GridLayoutPreset.SPLIT_2 -> 2
    GridLayoutPreset.GRID_3_FOCUS -> 3
    GridLayoutPreset.GRID_2X2 -> 4
    GridLayoutPreset.AUTO -> {
        var highest = 0
        paddedSlots.forEachIndexed { idx, id ->
            if (id != null && id in enabledIdSet) highest = idx + 1
        }
        val base = highest.coerceIn(1, FullscreenGridConfig.MAX_SLOTS)
        maxOf(base, (autoExtraSlotCount ?: base).coerceIn(1, FullscreenGridConfig.MAX_SLOTS))
    }
}

@Preview(name = "Grid Config Sheet Portrait", widthDp = 393, heightDp = 786)
@Preview(name = "Grid Config Sheet Landscape", widthDp = 786, heightDp = 393)
@Composable
fun GridConfigurationSheetPreview() {
    val cams = listOf(
        previewGridCamera("cam-1", "Raphael", "192.168.1.50"),
        previewGridCamera("cam-2", "Elena", "192.168.1.51"),
        previewGridCamera("cam-3", "Playroom", "192.168.1.52"),
        previewGridCamera("cam-4", "Hallway", "192.168.1.53", enabled = false)
    )
    BabyCamTheme(darkTheme = true) {
        GridConfigurationContent(
            currentConfig = FullscreenGridConfig(
                preset = GridLayoutPreset.GRID_3_FOCUS,
                slots = listOf(
                    GridSlotConfig(0, "cam-1"),
                    GridSlotConfig(1, "cam-2"),
                    GridSlotConfig(2, "cam-3"),
                    GridSlotConfig(3, null)
                )
            ),
            allCameras = cams,
            activeAudioCameraId = "cam-1",
            onCancel = {},
            onApply = {}
        )
    }
}

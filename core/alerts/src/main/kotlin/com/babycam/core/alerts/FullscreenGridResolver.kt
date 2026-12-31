/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.alerts

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.TriggerType

data class ResolvedGridSlot(
    val slotIndex: Int,
    val camera: CameraConfig?,
    val isPromotedAlert: Boolean,
    val isTopRow: Boolean,
    val isBottomRow: Boolean
)

data class ResolvedGridPlan(
    val effectivePreset: GridLayoutPreset,
    val slots: List<ResolvedGridSlot>,
    val effectiveCameraIds: List<String>,
    val usedFallback: Boolean
)

/**
 * Pure-Kotlin stateless resolver shared between `AlertCoordinator` (visible RTSP stream selection)
 * and `LiveMonitorViewModel` / `LiveImmersiveGridScreen` (slot topology & HUD clearance edges).
 */
object FullscreenGridResolver {

    fun resolve(
        config: FullscreenGridConfig,
        enabledCameras: List<CameraConfig>,
        promotedAlertCameraIds: List<String> = emptyList(),
        alertBadges: Map<String, AlertBadgeInfo> = emptyMap(),
        recordingCameraIds: Set<String> = emptySet(),
        activeAudioCameraId: String? = null,
        isLandscape: Boolean = false
    ): ResolvedGridPlan {
        if (enabledCameras.isEmpty()) {
            return ResolvedGridPlan(
                effectivePreset = GridLayoutPreset.SINGLE_1X1,
                slots = listOf(
                    ResolvedGridSlot(
                        slotIndex = 0,
                        camera = null,
                        isPromotedAlert = false,
                        isTopRow = true,
                        isBottomRow = true
                    )
                ),
                effectiveCameraIds = emptyList(),
                usedFallback = false
            )
        }

        val enabledById = enabledCameras.associateBy { it.id }
        val enabledIdSet = enabledById.keys

        if (enabledCameras.size == 1) {
            val sole = enabledCameras.first()
            val normalized = config.normalized(enabledIdSet)
            val configuredValidCount = normalized.slots.count { it.cameraId != null }
            return ResolvedGridPlan(
                effectivePreset = GridLayoutPreset.SINGLE_1X1,
                slots = listOf(
                    ResolvedGridSlot(
                        slotIndex = 0,
                        camera = sole,
                        isPromotedAlert = false,
                        isTopRow = true,
                        isBottomRow = true
                    )
                ),
                effectiveCameraIds = listOf(sole.id),
                usedFallback = config.slots.isNotEmpty() && configuredValidCount == 0
            )
        }

        val normalized = config.normalized(enabledIdSet)
        val padded = normalized.paddedSlotIds()
        val hasExplicitValidSlots = padded.any { it != null }

        var usedFallback = false
        val displayed: MutableList<String?> = if (!hasExplicitValidSlots) {
            // Auto-populate up to 4 enabled cameras (or fallback if explicit config lost all valid cameras)
            usedFallback = config.slots.isNotEmpty()
            val targetCount = when (config.preset) {
                GridLayoutPreset.SINGLE_1X1 -> 1
                GridLayoutPreset.SPLIT_2 -> 2
                GridLayoutPreset.GRID_3_FOCUS -> 3
                GridLayoutPreset.GRID_2X2 -> 4
                GridLayoutPreset.AUTO -> enabledCameras.size.coerceIn(1, FullscreenGridConfig.MAX_SLOTS)
            }
            MutableList(targetCount) { idx -> enabledCameras.getOrNull(idx)?.id }
        } else {
            val targetCount = when (config.preset) {
                GridLayoutPreset.SINGLE_1X1 -> 1
                GridLayoutPreset.SPLIT_2 -> 2
                GridLayoutPreset.GRID_3_FOCUS -> 3
                GridLayoutPreset.GRID_2X2 -> 4
                GridLayoutPreset.AUTO -> {
                    var highestOccupied = 0
                    for (i in padded.indices) {
                        if (padded[i] != null) highestOccupied = i + 1
                    }
                    highestOccupied.coerceIn(1, FullscreenGridConfig.MAX_SLOTS)
                }
            }
            val sliced = padded.take(targetCount).toMutableList()
            if (sliced.none { it != null }) {
                // Active slice became empty (e.g. preset narrowed after cameras only in slots 3..4) -> AUTO fallback
                usedFallback = true
                val fallbackCount = enabledCameras.size.coerceIn(1, FullscreenGridConfig.MAX_SLOTS)
                MutableList(fallbackCount) { idx -> enabledCameras.getOrNull(idx)?.id }
            } else {
                sliced
            }
        }

        val promotedApplied = LinkedHashSet<String>()
        for (promotedId in promotedAlertCameraIds) {
            if (promotedId !in enabledIdSet) continue
            if (promotedId in displayed) continue

            val emptyIdx = displayed.indexOfFirst { it == null }
            when {
                emptyIdx != -1 -> {
                    displayed[emptyIdx] = promotedId
                    promotedApplied.add(promotedId)
                }
                displayed.size < FullscreenGridConfig.MAX_SLOTS -> {
                    displayed.add(promotedId)
                    promotedApplied.add(promotedId)
                }
                else -> {
                    // All 4 slots occupied: scan slots 3 -> 0 for lowest-priority evictable tile
                    val promotedIsCry = alertBadges[promotedId]?.triggerType == TriggerType.TAPO_BABY_CRY
                    val evictIdx = findEvictableSlotIndex(
                        displayed = displayed,
                        recordingCameraIds = recordingCameraIds,
                        alertBadges = alertBadges,
                        activeAudioCameraId = activeAudioCameraId,
                        promotedIsCry = promotedIsCry
                    )
                    if (evictIdx != null) {
                        displayed[evictIdx] = promotedId
                        promotedApplied.add(promotedId)
                    }
                }
            }
        }

        val finalCount = displayed.size.coerceIn(1, FullscreenGridConfig.MAX_SLOTS)
        val effectivePreset = when (finalCount) {
            1 -> GridLayoutPreset.SINGLE_1X1
            2 -> GridLayoutPreset.SPLIT_2
            3 -> GridLayoutPreset.GRID_3_FOCUS
            else -> GridLayoutPreset.GRID_2X2
        }

        val slots = List(finalCount) { idx ->
            val camId = displayed[idx]
            val (isTopRow, isBottomRow) = computeEdgeFlags(
                slotIndex = idx,
                totalSlots = finalCount,
                isLandscape = isLandscape
            )
            ResolvedGridSlot(
                slotIndex = idx,
                camera = camId?.let { enabledById[it] },
                isPromotedAlert = camId != null && camId in promotedApplied,
                isTopRow = isTopRow,
                isBottomRow = isBottomRow
            )
        }

        return ResolvedGridPlan(
            effectivePreset = effectivePreset,
            slots = slots,
            effectiveCameraIds = displayed.filterNotNull().distinct(),
            usedFallback = usedFallback
        )
    }

    private fun findEvictableSlotIndex(
        displayed: List<String?>,
        recordingCameraIds: Set<String>,
        alertBadges: Map<String, AlertBadgeInfo>,
        activeAudioCameraId: String?,
        promotedIsCry: Boolean
    ): Int? {
        // First pass: non-recording, non-alerting, non-active-audio (slots 3 down to 0)
        for (i in displayed.lastIndex downTo 0) {
            val id = displayed[i] ?: return i
            if (id !in recordingCameraIds && id !in alertBadges && id != activeAudioCameraId) {
                return i
            }
        }
        // Second pass (only when promoted alert is TAPO_BABY_CRY): allow evicting non-recording, non-alerting active audio
        if (promotedIsCry) {
            for (i in displayed.lastIndex downTo 0) {
                val id = displayed[i] ?: return i
                if (id !in recordingCameraIds && id !in alertBadges) {
                    return i
                }
            }
        }
        // Never evict an active recording or simultaneously alerting tile when all 4 slots are active
        return null
    }

    internal fun computeEdgeFlags(
        slotIndex: Int,
        totalSlots: Int,
        isLandscape: Boolean
    ): Pair<Boolean, Boolean> = when (totalSlots) {
        1 -> true to true
        2 -> if (isLandscape) {
            true to true
        } else {
            (slotIndex == 0) to (slotIndex == 1)
        }
        3 -> if (isLandscape) {
            when (slotIndex) {
                0 -> true to true
                1 -> true to false
                else -> false to true
            }
        } else {
            (slotIndex == 0) to (slotIndex >= 1)
        }
        else -> (slotIndex <= 1) to (slotIndex >= 2)
    }
}

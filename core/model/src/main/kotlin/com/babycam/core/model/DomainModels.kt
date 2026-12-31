/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime

enum class TriggerType {
    TAPO_BABY_CRY,
    ONVIF_MOTION
}

enum class StreamQualityMode {
    AUTO,
    FORCED_HD,
    FORCED_SD
}

enum class ResolvedStreamTier {
    HD_MAIN,
    SD_SUB
}

enum class AlertOutcome {
    WOKE_SCREEN,
    REFRESHED_WAKE_FULLSCREEN,
    REFRESHED_WAKE_SPLIT,
    SWITCHED_MULTI_CAMERA_SPLIT,
    MANUAL_MODE_ALERT_FOCUS,
    SUPPRESSED_SETTINGS_GUARD,
    SUPPRESSED_SCHEDULE_INACTIVE,
    SUPPRESSED_CAMERA_DISABLED,
    SUPPRESSED_DEBOUNCE,
    UNMATCHED_TAPO_NOTIFICATION
}

data class CameraConfig(
    val id: String,
    val displayName: String,
    val enabled: Boolean,
    val host: String,
    val onvifPort: Int = 2020,
    val username: String,
    val hasStoredPassword: Boolean,
    val requiresPasswordReentry: Boolean = false,
    val clockOffsetMs: Long = 0L,
    val mainStreamUri: String,
    val subStreamUri: String,
    val mainProfileToken: String? = null,
    val subProfileToken: String? = null,
    val ptzSupported: Boolean = false,
    val ptzProfileToken: String? = null,
    val ptzTimeoutSupported: Boolean = true,
    val ptzPanMin: Float = -1f,
    val ptzPanMax: Float = 1f,
    val ptzTiltMin: Float = -1f,
    val ptzTiltMax: Float = 1f,
    val onvifMotionSupported: Boolean = false,
    val tapoCameraName: String = displayName,
    val tapoAliases: List<String> = emptyList(),
    val tapoKeywords: List<String> = DEFAULT_TAPO_CRY_KEYWORDS,
    val tapoNegativeKeywords: List<String> = DEFAULT_TAPO_NEGATIVE_KEYWORDS,
    val sortOrder: Int = 0
) {
    companion object {
        val DEFAULT_TAPO_CRY_KEYWORDS = listOf("baby crying", "cry detected")
        val DEFAULT_TAPO_NEGATIVE_KEYWORDS = listOf("not crying", "stopped crying", "crying detection")
    }
}

data class CameraSchedule(
    val id: String,
    val cameraId: String,
    val name: String,
    val enabled: Boolean,
    val activeDays: Set<DayOfWeek>,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val isAllDay: Boolean = false,
    val triggers: Set<TriggerType>
) {
    fun isStructurallyValid(): Boolean =
        activeDays.isNotEmpty() && triggers.isNotEmpty() && (isAllDay || startTime != endTime)
}

data class RawTapoNotification(
    val key: String,
    val packageName: String,
    val postTimeMs: Long,
    val title: String?,
    val text: String?,
    val bigText: String?,
    val subText: String?,
    val textLines: List<String>
)

data class AlertTriggerEvent(
    val eventId: String,
    val cameraId: String,
    val triggerType: TriggerType,
    val timestamp: Instant,
    val summary: String,
    val rawNotification: RawTapoNotification? = null
)

data class AlertLogEntry(
    val id: Long = 0L,
    val timestampMs: Long,
    val triggerType: TriggerType,
    val cameraId: String?,
    val cameraNameSnapshot: String?,
    val scheduleId: String?,
    val outcome: AlertOutcome,
    val reasonDetail: String,
    val rawTitle: String?,
    val rawText: String?,
    val rawBigText: String?,
    val rawSubText: String?,
    val rawTextLinesJson: String?
)

enum class GridLayoutPreset {
    AUTO,
    SINGLE_1X1,
    SPLIT_2,
    GRID_3_FOCUS,
    GRID_2X2
}

enum class TileScaleMode {
    FIT_LETTERBOX,
    FILL_CROP
}

data class GridSlotConfig(
    val slotIndex: Int,
    val cameraId: String?
)

data class FullscreenGridConfig(
    val preset: GridLayoutPreset = GridLayoutPreset.AUTO,
    val slots: List<GridSlotConfig> = emptyList(),
    val tileScaleMode: TileScaleMode = TileScaleMode.FIT_LETTERBOX,
    val preferImmersiveOnSplit: Boolean = false
) {
    /**
     * Normalizes slots to indices `0 until MAX_SLOTS`, removes unknown/disabled camera IDs,
     * and deduplicates non-null camera IDs (retaining the first occurrence).
     */
    fun normalized(enabledCameraIds: Set<String>): FullscreenGridConfig {
        if (slots.isEmpty()) return this
        val byIndex = arrayOfNulls<String>(MAX_SLOTS)
        val seen = HashSet<String>(MAX_SLOTS)
        for (slot in slots.sortedBy { it.slotIndex }) {
            if (slot.slotIndex !in 0 until MAX_SLOTS) continue
            val id = slot.cameraId?.takeIf { it.isNotBlank() && it in enabledCameraIds }
            if (id != null && seen.add(id)) {
                byIndex[slot.slotIndex] = id
            }
        }
        val normalizedSlots = List(MAX_SLOTS) { idx -> GridSlotConfig(idx, byIndex[idx]) }
        return copy(slots = normalizedSlots)
    }

    /** Returns a length-[MAX_SLOTS] list of slot camera IDs (filling missing entries with null). */
    fun paddedSlotIds(): List<String?> {
        val array = arrayOfNulls<String>(MAX_SLOTS)
        for (slot in slots) {
            if (slot.slotIndex in 0 until MAX_SLOTS) {
                array[slot.slotIndex] = slot.cameraId?.takeIf { it.isNotBlank() }
            }
        }
        return array.toList()
    }

    /** Assigns [cameraId] to [slotIndex], atomically swapping if [cameraId] already occupies another slot. */
    fun assignSlot(slotIndex: Int, cameraId: String?): FullscreenGridConfig {
        if (slotIndex !in 0 until MAX_SLOTS) return this
        val mutable = paddedSlotIds().toMutableList()
        val normalizedId = cameraId?.takeIf { it.isNotBlank() }
        val previous = mutable[slotIndex]
        if (normalizedId != null) {
            val existingIdx = mutable.indexOf(normalizedId)
            if (existingIdx != -1 && existingIdx != slotIndex) {
                mutable[existingIdx] = previous
            }
        }
        mutable[slotIndex] = normalizedId
        return copy(slots = mutable.mapIndexed { idx, id -> GridSlotConfig(idx, id) })
    }

    /** Atomically swaps the camera assignments of [indexA] and [indexB]. */
    fun swapSlots(indexA: Int, indexB: Int): FullscreenGridConfig {
        if (indexA !in 0 until MAX_SLOTS || indexB !in 0 until MAX_SLOTS || indexA == indexB) return this
        val mutable = paddedSlotIds().toMutableList()
        val tmp = mutable[indexA]
        mutable[indexA] = mutable[indexB]
        mutable[indexB] = tmp
        return copy(slots = mutable.mapIndexed { idx, id -> GridSlotConfig(idx, id) })
    }

    companion object {
        const val MAX_SLOTS = 4
    }
}

data class UserPreferences(
    val monitoringEnabled: Boolean = true,
    val tapoPackageName: String = "com.tplink.iot",
    val triggerDebounceSeconds: Int = 10,
    val holdCpuWakeLockWhileMonitoring: Boolean = false,
    val defaultSplitAutoAudioCameraId: String? = null,
    val alertLogMaxEntries: Int = 500,
    val alertLogRetentionDays: Int = 30,
    val logIgnoredTapoSummaries: Boolean = false,
    val fullscreenGridConfig: FullscreenGridConfig = FullscreenGridConfig()
)

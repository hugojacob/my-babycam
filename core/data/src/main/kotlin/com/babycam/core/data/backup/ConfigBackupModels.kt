/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.backup

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.UserPreferences
import kotlinx.serialization.Serializable

@Serializable
data class BabyCamBackupV1(
    val schemaVersion: Int,
    val exportedAtIso: String,
    val appPreferences: BackupAppPreferences,
    val credentialBlock: BackupCredentialBlock,
    val cameras: List<BackupCamera>
)

@Serializable
data class BackupAppPreferences(
    val monitoringEnabled: Boolean = true,
    val tapoPackageName: String = "com.tplink.iot",
    val triggerDebounceSeconds: Int = 10,
    val holdCpuWakeLockWhileMonitoring: Boolean = false,
    val defaultSplitAutoAudioCameraId: String? = null,
    val alertLogMaxEntries: Int = 500,
    val alertLogRetentionDays: Int = 30,
    val logIgnoredTapoSummaries: Boolean = false
)

@Serializable
data class BackupCredentialBlock(
    val mode: String,
    val kdf: String? = null,
    val saltBase64: String? = null,
    val iterations: Int? = null,
    val ivBase64: String? = null,
    val ciphertextBase64: String? = null
)

@Serializable
data class BackupCamera(
    val id: String,
    val displayName: String,
    val enabled: Boolean,
    val host: String,
    val onvifPort: Int = 2020,
    val username: String,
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
    val tapoCameraName: String,
    val tapoAliases: List<String> = emptyList(),
    val tapoKeywords: List<String> = CameraConfig.DEFAULT_TAPO_CRY_KEYWORDS,
    val tapoNegativeKeywords: List<String> = CameraConfig.DEFAULT_TAPO_NEGATIVE_KEYWORDS,
    val sortOrder: Int = 0,
    val schedules: List<BackupSchedule> = emptyList()
)

@Serializable
data class BackupSchedule(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val activeDays: List<String>,
    val startTime: String,
    val endTime: String,
    val isAllDay: Boolean = false,
    val triggers: List<String>
)

enum class ImportMode {
    MERGE,
    REPLACE
}

data class MergeCollision(
    val importedCameraId: String,
    val importedDisplayName: String,
    val existingCameraId: String,
    val existingDisplayName: String,
    val host: String,
    val onvifPort: Int
)

data class BackupPreview(
    val schemaVersion: Int,
    val exportedAtIso: String,
    val appPreferences: UserPreferences,
    val cameras: List<CameraConfig>,
    val schedules: List<CameraSchedule>,
    val isEncrypted: Boolean,
    val mergeCollisions: List<MergeCollision>,
    val clearedDanglingAudioCameraId: Boolean,
    internal val decryptedPasswords: Map<String, String>
)

data class ImportResult(
    val mode: ImportMode,
    val importedCamerasCount: Int,
    val importedSchedulesCount: Int,
    val camerasRequiringPasswordReentry: List<String>,
    val deduplicatedCollisionCount: Int
)

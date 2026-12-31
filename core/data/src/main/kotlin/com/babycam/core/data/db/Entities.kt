/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "cameras",
    indices = [
        Index(value = ["sortOrder"]),
        Index(value = ["host", "onvifPort"], unique = true)
    ]
)
data class CameraEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val enabled: Boolean,
    val host: String,
    val onvifPort: Int,
    val username: String,
    val requiresPasswordReentry: Boolean = false,
    val clockOffsetMs: Long = 0L,
    val mainStreamUri: String,
    val subStreamUri: String,
    val mainProfileToken: String?,
    val subProfileToken: String?,
    val ptzSupported: Boolean,
    val ptzProfileToken: String?,
    val ptzTimeoutSupported: Boolean = true,
    val ptzPanMin: Float = -1f,
    val ptzPanMax: Float = 1f,
    val ptzTiltMin: Float = -1f,
    val ptzTiltMax: Float = 1f,
    val onvifMotionSupported: Boolean,
    val tapoCameraName: String,
    val tapoAliasesJson: String,
    val tapoKeywordsJson: String,
    val tapoNegativeKeywordsJson: String,
    val sortOrder: Int
)

/**
 * Dedicated credential table (single source of truth for encrypted passwords).
 * Separating credentials from CameraEntity ensures Merge+REDACTED upserts never clobber
 * existing passwords, while Replace/Delete automatically purges credentials via ON DELETE CASCADE.
 */
@Entity(
    tableName = "camera_credentials",
    foreignKeys = [
        ForeignKey(
            entity = CameraEntity::class,
            parentColumns = ["id"],
            childColumns = ["cameraId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class CameraCredentialEntity(
    @PrimaryKey val cameraId: String,
    val encryptedPasswordBase64: String,
    val passwordIvBase64: String
)

@Entity(
    tableName = "camera_schedules",
    foreignKeys = [
        ForeignKey(
            entity = CameraEntity::class,
            parentColumns = ["id"],
            childColumns = ["cameraId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["cameraId"]),
        Index(value = ["enabled"])
    ]
)
data class CameraScheduleEntity(
    @PrimaryKey val id: String,
    val cameraId: String,
    val name: String,
    val enabled: Boolean,
    val activeDaysMask: Int,
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
    val isAllDay: Boolean = false,
    val triggersMask: Int
)

@Entity(
    tableName = "alert_logs",
    foreignKeys = [
        ForeignKey(
            entity = CameraEntity::class,
            parentColumns = ["id"],
            childColumns = ["cameraId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["timestampMs"]),
        Index(value = ["cameraId", "timestampMs"]),
        Index(value = ["outcome"])
    ]
)
data class AlertLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long,
    val triggerType: String,
    val cameraId: String?,
    val cameraNameSnapshot: String?,
    val scheduleId: String?,
    val outcome: String,
    val reasonDetail: String,
    val rawTitle: String?,
    val rawText: String?,
    val rawBigText: String?,
    val rawSubText: String?,
    val rawTextLinesJson: String?
)

data class CameraWithCredentialStatus(
    @Embedded val camera: CameraEntity,
    val hasStoredPassword: Boolean
)

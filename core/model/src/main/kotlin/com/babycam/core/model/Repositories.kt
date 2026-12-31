/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model

import kotlinx.coroutines.flow.Flow

interface CameraRepository {
    val cameras: Flow<List<CameraConfig>>
    suspend fun getAll(): List<CameraConfig>
    suspend fun getById(id: String): CameraConfig?
    suspend fun upsert(camera: CameraConfig, plainPassword: String? = null)
    suspend fun setEnabled(cameraId: String, enabled: Boolean)
    suspend fun updateClockOffset(cameraId: String, offsetMs: Long)
    suspend fun updatePtzTimeoutSupported(cameraId: String, supported: Boolean)
    suspend fun markRequiresPasswordReentry(cameraId: String, required: Boolean)
    suspend fun delete(cameraId: String)
}

interface ScheduleRepository {
    val schedules: Flow<List<CameraSchedule>>
    fun schedulesForCamera(cameraId: String): Flow<List<CameraSchedule>>
    suspend fun getAll(): List<CameraSchedule>
    suspend fun upsert(schedule: CameraSchedule)
    suspend fun setEnabled(scheduleId: String, enabled: Boolean)
    suspend fun delete(scheduleId: String)
}

interface AlertLogRepository {
    fun observeLogs(limit: Int = 500): Flow<List<AlertLogEntry>>
    suspend fun append(entry: AlertLogEntry, maxEntries: Int, retentionDays: Int)
    suspend fun clearAll()
}

interface UserPreferencesRepository {
    val preferences: Flow<UserPreferences>
    suspend fun current(): UserPreferences
    suspend fun update(transform: (UserPreferences) -> UserPreferences)
}

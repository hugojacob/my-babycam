/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CameraDao {

    @Query(
        """
        SELECT c.*, EXISTS(
            SELECT 1 FROM camera_credentials cc WHERE cc.cameraId = c.id
        ) AS hasStoredPassword
        FROM cameras c
        ORDER BY c.sortOrder ASC, c.id ASC
        """
    )
    fun observeAllWithCredentialStatus(): Flow<List<CameraWithCredentialStatus>>

    @Query(
        """
        SELECT c.*, EXISTS(
            SELECT 1 FROM camera_credentials cc WHERE cc.cameraId = c.id
        ) AS hasStoredPassword
        FROM cameras c
        ORDER BY c.sortOrder ASC, c.id ASC
        """
    )
    suspend fun getAllWithCredentialStatus(): List<CameraWithCredentialStatus>

    @Query(
        """
        SELECT c.*, EXISTS(
            SELECT 1 FROM camera_credentials cc WHERE cc.cameraId = c.id
        ) AS hasStoredPassword
        FROM cameras c
        WHERE c.id = :id
        LIMIT 1
        """
    )
    suspend fun getByIdWithCredentialStatus(id: String): CameraWithCredentialStatus?

    @Upsert
    suspend fun upsert(camera: CameraEntity)

    @Query("UPDATE cameras SET enabled = :enabled WHERE id = :cameraId")
    suspend fun setEnabled(cameraId: String, enabled: Boolean)

    @Query("UPDATE cameras SET clockOffsetMs = :offsetMs WHERE id = :cameraId")
    suspend fun updateClockOffset(cameraId: String, offsetMs: Long)

    @Query("UPDATE cameras SET ptzTimeoutSupported = :supported WHERE id = :cameraId")
    suspend fun updatePtzTimeoutSupported(cameraId: String, supported: Boolean)

    @Query("UPDATE cameras SET requiresPasswordReentry = :required WHERE id = :cameraId")
    suspend fun markRequiresPasswordReentry(cameraId: String, required: Boolean)

    @Query("DELETE FROM cameras WHERE id = :cameraId")
    suspend fun deleteById(cameraId: String)

    @Query("DELETE FROM cameras WHERE id IN (:cameraIds)")
    suspend fun deleteByIds(cameraIds: List<String>)
}

@Dao
interface CameraCredentialDao {

    @Query("SELECT * FROM camera_credentials WHERE cameraId = :cameraId LIMIT 1")
    suspend fun getByCameraId(cameraId: String): CameraCredentialEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM camera_credentials WHERE cameraId = :cameraId)")
    suspend fun exists(cameraId: String): Boolean

    @Upsert
    suspend fun upsert(credential: CameraCredentialEntity)

    @Query("DELETE FROM camera_credentials WHERE cameraId = :cameraId")
    suspend fun deleteByCameraId(cameraId: String)
}

@Dao
interface CameraScheduleDao {

    @Query("SELECT * FROM camera_schedules ORDER BY cameraId ASC, id ASC")
    fun observeAll(): Flow<List<CameraScheduleEntity>>

    @Query("SELECT * FROM camera_schedules WHERE cameraId = :cameraId ORDER BY id ASC")
    fun observeForCamera(cameraId: String): Flow<List<CameraScheduleEntity>>

    @Query("SELECT * FROM camera_schedules ORDER BY cameraId ASC, id ASC")
    suspend fun getAll(): List<CameraScheduleEntity>

    @Upsert
    suspend fun upsert(schedule: CameraScheduleEntity)

    @Query("UPDATE camera_schedules SET enabled = :enabled WHERE id = :scheduleId")
    suspend fun setEnabled(scheduleId: String, enabled: Boolean)

    @Query("DELETE FROM camera_schedules WHERE id = :scheduleId")
    suspend fun deleteById(scheduleId: String)

    @Query("DELETE FROM camera_schedules WHERE cameraId = :cameraId AND id NOT IN (:keepScheduleIds)")
    suspend fun deleteRemovedForCamera(cameraId: String, keepScheduleIds: List<String>)

    @Query("DELETE FROM camera_schedules WHERE cameraId = :cameraId")
    suspend fun deleteAllForCamera(cameraId: String)
}

@Dao
interface AlertLogDao {

    @Query("SELECT * FROM alert_logs ORDER BY timestampMs DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AlertLogEntity>>

    @Insert
    suspend fun insert(entry: AlertLogEntity): Long

    @Query("DELETE FROM alert_logs WHERE timestampMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query(
        """
        DELETE FROM alert_logs
        WHERE id NOT IN (
            SELECT id FROM alert_logs ORDER BY timestampMs DESC, id DESC LIMIT :maxEntries
        )
        """
    )
    suspend fun deleteOverflowBeyond(maxEntries: Int): Int

    @Query("DELETE FROM alert_logs")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM alert_logs")
    suspend fun count(): Int
}

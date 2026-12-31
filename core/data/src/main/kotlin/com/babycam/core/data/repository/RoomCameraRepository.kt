/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.repository

import androidx.room.withTransaction
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.data.db.CameraDao
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CredentialVault
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomCameraRepository(
    private val database: BabyCamDatabase,
    private val cameraDao: CameraDao,
    private val credentialVault: CredentialVault
) : CameraRepository {

    override val cameras: Flow<List<CameraConfig>> =
        cameraDao.observeAllWithCredentialStatus().map { rows ->
            rows.map(EntityMappers::toDomain)
        }

    override suspend fun getAll(): List<CameraConfig> =
        cameraDao.getAllWithCredentialStatus().map(EntityMappers::toDomain)

    override suspend fun getById(id: String): CameraConfig? =
        cameraDao.getByIdWithCredentialStatus(id)?.let(EntityMappers::toDomain)

    override suspend fun upsert(camera: CameraConfig, plainPassword: String?) {
        database.withTransaction {
            val reentryRequired = if (plainPassword != null) false else camera.requiresPasswordReentry
            cameraDao.upsert(EntityMappers.toEntity(camera, requiresPasswordReentryOverride = reentryRequired))
            if (plainPassword != null) {
                credentialVault.savePassword(camera.id, plainPassword)
            }
        }
    }

    override suspend fun setEnabled(cameraId: String, enabled: Boolean) {
        cameraDao.setEnabled(cameraId, enabled)
    }

    override suspend fun updateClockOffset(cameraId: String, offsetMs: Long) {
        cameraDao.updateClockOffset(cameraId, offsetMs)
    }

    override suspend fun updatePtzTimeoutSupported(cameraId: String, supported: Boolean) {
        cameraDao.updatePtzTimeoutSupported(cameraId, supported)
    }

    override suspend fun markRequiresPasswordReentry(cameraId: String, required: Boolean) {
        cameraDao.markRequiresPasswordReentry(cameraId, required)
    }

    override suspend fun delete(cameraId: String) {
        cameraDao.deleteById(cameraId)
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.repository

import com.babycam.core.data.db.CameraScheduleDao
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.ScheduleRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomScheduleRepository(
    private val scheduleDao: CameraScheduleDao
) : ScheduleRepository {

    override val schedules: Flow<List<CameraSchedule>> =
        scheduleDao.observeAll().map { list -> list.map(EntityMappers::toDomain) }

    override fun schedulesForCamera(cameraId: String): Flow<List<CameraSchedule>> =
        scheduleDao.observeForCamera(cameraId).map { list -> list.map(EntityMappers::toDomain) }

    override suspend fun getAll(): List<CameraSchedule> =
        scheduleDao.getAll().map(EntityMappers::toDomain)

    override suspend fun upsert(schedule: CameraSchedule) {
        scheduleDao.upsert(EntityMappers.toEntity(schedule))
    }

    override suspend fun setEnabled(scheduleId: String, enabled: Boolean) {
        scheduleDao.setEnabled(scheduleId, enabled)
    }

    override suspend fun delete(scheduleId: String) {
        scheduleDao.deleteById(scheduleId)
    }
}

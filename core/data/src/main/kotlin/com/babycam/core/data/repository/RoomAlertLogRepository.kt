/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.repository

import androidx.room.withTransaction
import com.babycam.core.data.db.AlertLogDao
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertLogRepository
import com.babycam.core.model.ClockProvider
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class RoomAlertLogRepository(
    private val database: BabyCamDatabase,
    private val alertLogDao: AlertLogDao,
    private val clockProvider: ClockProvider = SystemClockProvider
) : AlertLogRepository {

    private val insertCounter = AtomicInteger(0)
    private val writeMutex = Mutex()

    override fun observeLogs(limit: Int): Flow<List<AlertLogEntry>> {
        if (limit <= 0) return flowOf(emptyList())
        return alertLogDao.observeRecent(limit).map { rows ->
            rows.map(EntityMappers::toDomain)
        }
    }

    override suspend fun append(entry: AlertLogEntry, maxEntries: Int, retentionDays: Int) {
        val cappedEntity = EntityMappers.toCappedEntity(entry)
        writeMutex.withLock {
            alertLogDao.insert(cappedEntity)
            val count = insertCounter.incrementAndGet()
            if (count % PRUNE_INTERVAL == 0) {
                pruneLocked(maxEntries = maxEntries, retentionDays = retentionDays)
            }
        }
    }

    override suspend fun clearAll() {
        writeMutex.withLock {
            alertLogDao.clearAll()
            insertCounter.set(0)
        }
    }

    private suspend fun pruneLocked(maxEntries: Int, retentionDays: Int) {
        database.withTransaction {
            if (retentionDays > 0) {
                val cutoffMs = clockProvider.now().toEpochMilli() - retentionDays.toLong() * MILLIS_PER_DAY
                alertLogDao.deleteOlderThan(cutoffMs)
            }
            if (maxEntries <= 0) {
                alertLogDao.clearAll()
            } else {
                alertLogDao.deleteOverflowBeyond(maxEntries)
            }
        }
    }

    companion object {
        const val PRUNE_INTERVAL = 25
        private const val MILLIS_PER_DAY = 86_400_000L

        private object SystemClockProvider : ClockProvider {
            override fun now(): Instant = Instant.now()
            override fun zoneId(): ZoneId = ZoneId.systemDefault()
        }
    }
}

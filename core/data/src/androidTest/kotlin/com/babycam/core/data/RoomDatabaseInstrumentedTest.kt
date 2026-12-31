/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.babycam.core.data.db.AlertLogEntity
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.data.db.CameraCredentialEntity
import com.babycam.core.data.db.CameraEntity
import com.babycam.core.data.db.CameraScheduleEntity
import com.babycam.core.data.repository.EntityMappers
import java.time.DayOfWeek
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomDatabaseInstrumentedTest {

    private lateinit var database: BabyCamDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = BabyCamDatabase.createInMemory(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun cameraDaoUpsertAndObserveAllWithCredentialStatusJoin() = runTest {
        val cameraDao = database.cameraDao()
        val credentialDao = database.cameraCredentialDao()

        cameraDao.upsert(sampleCameraEntity(id = "cam-1", host = "192.168.1.50", sortOrder = 1))
        cameraDao.upsert(sampleCameraEntity(id = "cam-2", host = "192.168.1.51", sortOrder = 0))

        val initial = cameraDao.observeAllWithCredentialStatus().first()
        assertEquals(listOf("cam-2", "cam-1"), initial.map { it.camera.id })
        assertTrue(initial.all { !it.hasStoredPassword })

        credentialDao.upsert(
            CameraCredentialEntity(
                cameraId = "cam-1",
                encryptedPasswordBase64 = "Y2lwaGVy",
                passwordIvBase64 = "aXYxMjM0NTY3ODkw"
            )
        )

        val withCred = cameraDao.observeAllWithCredentialStatus().first()
        val byId = withCred.associateBy { it.camera.id }
        assertTrue(byId.getValue("cam-1").hasStoredPassword)
        assertFalse(byId.getValue("cam-2").hasStoredPassword)

        // Updating CameraEntity via @Upsert must preserve child camera_credentials row
        cameraDao.upsert(
            sampleCameraEntity(id = "cam-1", host = "192.168.1.50", sortOrder = 1)
                .copy(displayName = "Nursery Updated")
        )
        val afterUpdate = cameraDao.getByIdWithCredentialStatus("cam-1")!!
        assertEquals("Nursery Updated", afterUpdate.camera.displayName)
        assertTrue(afterUpdate.hasStoredPassword)
    }

    @Test
    fun cameraCredentialsCascadeDeletesWithCamera() = runTest {
        val cameraDao = database.cameraDao()
        val credentialDao = database.cameraCredentialDao()

        cameraDao.upsert(sampleCameraEntity(id = "cam-cascade-cred"))
        credentialDao.upsert(
            CameraCredentialEntity(
                cameraId = "cam-cascade-cred",
                encryptedPasswordBase64 = "ZW5j",
                passwordIvBase64 = "aXY="
            )
        )
        assertTrue(credentialDao.exists("cam-cascade-cred"))

        cameraDao.deleteById("cam-cascade-cred")

        assertFalse(credentialDao.exists("cam-cascade-cred"))
        assertNull(credentialDao.getByCameraId("cam-cascade-cred"))
    }

    @Test
    fun cameraSchedulesCascadeDeletesWithCameraAndStoresIsoDaysMask() = runTest {
        val cameraDao = database.cameraDao()
        val scheduleDao = database.cameraScheduleDao()

        cameraDao.upsert(sampleCameraEntity(id = "cam-cascade-sched"))

        val isoDays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.SUNDAY)
        val expectedMask = (1 shl 0) or (1 shl 2) or (1 shl 6)
        assertEquals(expectedMask, EntityMappers.encodeActiveDaysMask(isoDays))
        assertEquals(isoDays, EntityMappers.decodeActiveDaysMask(expectedMask))

        scheduleDao.upsert(
            CameraScheduleEntity(
                id = "sched-1",
                cameraId = "cam-cascade-sched",
                name = "Bedtime",
                enabled = true,
                activeDaysMask = expectedMask,
                startMinuteOfDay = 21 * 60,
                endMinuteOfDay = 7 * 60,
                isAllDay = false,
                triggersMask = 3
            )
        )

        val loaded = scheduleDao.observeForCamera("cam-cascade-sched").first()
        assertEquals(1, loaded.size)
        assertEquals(expectedMask, loaded.single().activeDaysMask)

        cameraDao.deleteById("cam-cascade-sched")
        assertTrue(scheduleDao.getAll().isEmpty())
    }

    @Test
    fun alertLogsSetNullOnCameraDeleteAndPruneRetentionQueries() = runTest {
        val cameraDao = database.cameraDao()
        val alertLogDao = database.alertLogDao()

        cameraDao.upsert(sampleCameraEntity(id = "cam-log"))

        alertLogDao.insert(sampleAlertLogEntity(timestampMs = 1_000L, cameraId = "cam-log", detail = "old-1"))
        alertLogDao.insert(sampleAlertLogEntity(timestampMs = 2_000L, cameraId = "cam-log", detail = "old-2"))
        alertLogDao.insert(sampleAlertLogEntity(timestampMs = 10_000L, cameraId = "cam-log", detail = "recent-1"))
        alertLogDao.insert(sampleAlertLogEntity(timestampMs = 11_000L, cameraId = "cam-log", detail = "recent-2"))
        alertLogDao.insert(sampleAlertLogEntity(timestampMs = 12_000L, cameraId = "cam-log", detail = "recent-3"))

        // Deleting camera sets cameraId = NULL via ON DELETE SET_NULL without deleting rows
        cameraDao.deleteById("cam-log")
        val afterCameraDelete = alertLogDao.observeRecent(10).first()
        assertEquals(5, afterCameraDelete.size)
        assertTrue(afterCameraDelete.all { it.cameraId == null })
        assertTrue(afterCameraDelete.all { it.cameraNameSnapshot == "Nursery" })

        // Prune older than cutoffMs = 5_000L
        val deletedByAge = alertLogDao.deleteOlderThan(5_000L)
        assertEquals(2, deletedByAge)
        assertEquals(3, alertLogDao.count())

        // Prune overflow beyond maxEntries = 2 (keeps newest 2 by timestampMs DESC, id DESC)
        val deletedOverflow = alertLogDao.deleteOverflowBeyond(2)
        assertEquals(1, deletedOverflow)
        val remaining = alertLogDao.observeRecent(10).first()
        assertEquals(listOf("recent-3", "recent-2"), remaining.map { it.reasonDetail })
    }

    @Test
    fun withTransactionRollsBackAllWritesWhenExceptionThrown() = runTest {
        val cameraDao = database.cameraDao()
        val credentialDao = database.cameraCredentialDao()

        try {
            database.withTransaction {
                cameraDao.upsert(sampleCameraEntity(id = "cam-rollback"))
                credentialDao.upsert(
                    CameraCredentialEntity(
                        cameraId = "cam-rollback",
                        encryptedPasswordBase64 = "ZW5j",
                        passwordIvBase64 = "aXY="
                    )
                )
                throw IllegalStateException("Simulated mid-transaction failure")
            }
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
            // Expected
        }

        assertNull(cameraDao.getByIdWithCredentialStatus("cam-rollback"))
        assertFalse(credentialDao.exists("cam-rollback"))
    }

    private fun sampleCameraEntity(
        id: String,
        host: String = "192.168.1.50",
        sortOrder: Int = 0
    ): CameraEntity = CameraEntity(
        id = id,
        displayName = "Nursery",
        enabled = true,
        host = host,
        onvifPort = 2020,
        username = "cam_local",
        requiresPasswordReentry = false,
        clockOffsetMs = 0L,
        mainStreamUri = "rtsp://$host:554/stream1",
        subStreamUri = "rtsp://$host:554/stream2",
        mainProfileToken = "profile_1",
        subProfileToken = "profile_2",
        ptzSupported = true,
        ptzProfileToken = "profile_1",
        ptzTimeoutSupported = true,
        ptzPanMin = -1f,
        ptzPanMax = 1f,
        ptzTiltMin = -1f,
        ptzTiltMax = 1f,
        onvifMotionSupported = true,
        tapoCameraName = "Nursery",
        tapoAliasesJson = "[]",
        tapoKeywordsJson = "[\"baby crying\"]",
        tapoNegativeKeywordsJson = "[\"not crying\"]",
        sortOrder = sortOrder
    )

    private fun sampleAlertLogEntity(
        timestampMs: Long,
        cameraId: String?,
        detail: String
    ): AlertLogEntity = AlertLogEntity(
        timestampMs = timestampMs,
        triggerType = "TAPO_BABY_CRY",
        cameraId = cameraId,
        cameraNameSnapshot = "Nursery",
        scheduleId = null,
        outcome = "WOKE_SCREEN",
        reasonDetail = detail,
        rawTitle = "Tapo",
        rawText = "Baby crying",
        rawBigText = null,
        rawSubText = null,
        rawTextLinesJson = null
    )
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.babycam.core.data.FakeClockProvider
import com.babycam.core.data.FakeKeyStoreProvider
import com.babycam.core.data.TestFixtures
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.data.security.AndroidKeystoreCredentialVault
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.TileScaleMode
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomRepositoriesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: BabyCamDatabase
    private lateinit var keyStoreProvider: FakeKeyStoreProvider
    private lateinit var credentialVault: AndroidKeystoreCredentialVault
    private lateinit var clockProvider: FakeClockProvider
    private lateinit var cameraRepository: RoomCameraRepository
    private lateinit var scheduleRepository: RoomScheduleRepository
    private lateinit var alertLogRepository: RoomAlertLogRepository
    private lateinit var preferencesRepository: DataStoreUserPreferencesRepository

    @Before
    fun setUp() {
        database = BabyCamDatabase.createInMemory(ApplicationProvider.getApplicationContext())
        keyStoreProvider = FakeKeyStoreProvider()
        credentialVault = AndroidKeystoreCredentialVault(
            credentialDao = database.cameraCredentialDao(),
            keyStoreProvider = keyStoreProvider
        )
        clockProvider = FakeClockProvider()
        cameraRepository = RoomCameraRepository(database, database.cameraDao(), credentialVault)
        scheduleRepository = RoomScheduleRepository(database.cameraScheduleDao())
        alertLogRepository = RoomAlertLogRepository(database, database.alertLogDao(), clockProvider)

        val dsFile = File(tempFolder.newFolder("datastore"), "prefs.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            produceFile = { dsFile }
        )
        preferencesRepository = DataStoreUserPreferencesRepository(dataStore)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `camera upsert preserves credentials and schedules while delete cascades credentials and sets alert_logs cameraId null`() = runTest {
        val cam = TestFixtures.camera(id = "cam-1", requiresPasswordReentry = true)
        cameraRepository.upsert(cam, plainPassword = "cam-password")
        scheduleRepository.upsert(TestFixtures.schedule(id = "sched-1", cameraId = "cam-1"))
        alertLogRepository.append(
            entry = AlertLogEntry(
                timestampMs = 1000L,
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = "cam-1",
                cameraNameSnapshot = "Nursery Crib",
                scheduleId = "sched-1",
                outcome = AlertOutcome.WOKE_SCREEN,
                reasonDetail = "Matched baby crying",
                rawTitle = "Tapo",
                rawText = "Baby crying",
                rawBigText = null,
                rawSubText = null,
                rawTextLinesJson = null
            ),
            maxEntries = 500,
            retentionDays = 30
        )

        val loaded = cameraRepository.getById("cam-1")!!
        assertTrue(loaded.hasStoredPassword)
        assertFalse(loaded.requiresPasswordReentry)
        assertEquals(CredentialReadResult.Found("cam-password"), credentialVault.readPassword("cam-1"))

        // Upserting camera metadata without password must NOT cascade-delete credential or schedule
        cameraRepository.upsert(loaded.copy(displayName = "Nursery Updated"), plainPassword = null)
        assertEquals("Nursery Updated", cameraRepository.getById("cam-1")?.displayName)
        assertEquals(CredentialReadResult.Found("cam-password"), credentialVault.readPassword("cam-1"))
        assertEquals(1, scheduleRepository.getAll().size)

        // Update flags & offsets
        cameraRepository.setEnabled("cam-1", false)
        cameraRepository.updateClockOffset("cam-1", 12_500L)
        cameraRepository.updatePtzTimeoutSupported("cam-1", false)
        cameraRepository.markRequiresPasswordReentry("cam-1", true)
        val afterUpdates = cameraRepository.getById("cam-1")!!
        assertFalse(afterUpdates.enabled)
        assertEquals(12_500L, afterUpdates.clockOffsetMs)
        assertFalse(afterUpdates.ptzTimeoutSupported)
        assertTrue(afterUpdates.requiresPasswordReentry)

        // Delete camera -> cascades camera_credentials & camera_schedules, sets alert_logs.cameraId = null
        cameraRepository.delete("cam-1")
        assertNull(cameraRepository.getById("cam-1"))
        assertNull(database.cameraCredentialDao().getByCameraId("cam-1"))
        assertTrue(scheduleRepository.getAll().isEmpty())

        val logs = alertLogRepository.observeLogs().first()
        assertEquals(1, logs.size)
        assertNull(logs.first().cameraId)
        assertEquals("Nursery Crib", logs.first().cameraNameSnapshot)
    }

    @Test
    fun `cameras flow updates hasStoredPassword reactively when credential changes`() = runTest {
        val cam = TestFixtures.camera(id = "cam-reactive")
        cameraRepository.upsert(cam, plainPassword = null)

        cameraRepository.cameras.test {
            val initial = awaitItem()
            assertEquals(1, initial.size)
            assertFalse(initial.first().hasStoredPassword)

            credentialVault.savePassword("cam-reactive", "pw")
            val afterSave = awaitItem()
            assertTrue(afterSave.first().hasStoredPassword)

            credentialVault.deletePassword("cam-reactive")
            val afterDelete = awaitItem()
            assertFalse(afterDelete.first().hasStoredPassword)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `schedule repository uses strict ISO day bitmask and preserves all fields`() = runTest {
        cameraRepository.upsert(TestFixtures.camera(id = "cam-1"))
        val expectedMasks = mapOf(
            DayOfWeek.MONDAY to 1,
            DayOfWeek.TUESDAY to 2,
            DayOfWeek.WEDNESDAY to 4,
            DayOfWeek.THURSDAY to 8,
            DayOfWeek.FRIDAY to 16,
            DayOfWeek.SATURDAY to 32,
            DayOfWeek.SUNDAY to 64
        )
        for ((day, bit) in expectedMasks) {
            assertEquals(bit, EntityMappers.encodeActiveDaysMask(setOf(day)))
            assertEquals(setOf(day), EntityMappers.decodeActiveDaysMask(bit))
        }

        val allDaySchedule = TestFixtures.schedule(
            id = "sched-allday",
            cameraId = "cam-1",
            activeDays = setOf(DayOfWeek.FRIDAY, DayOfWeek.SUNDAY),
            startTime = LocalTime.of(0, 0),
            endTime = LocalTime.of(0, 0),
            isAllDay = true,
            triggers = setOf(TriggerType.ONVIF_MOTION)
        )
        scheduleRepository.upsert(allDaySchedule)

        val entity = database.cameraScheduleDao().getAll().single()
        assertEquals((1 shl 4) or (1 shl 6), entity.activeDaysMask)
        assertTrue(entity.isAllDay)
        assertEquals(2, entity.triggersMask)

        val domainList = scheduleRepository.schedulesForCamera("cam-1").first()
        assertEquals(listOf(allDaySchedule), domainList)

        scheduleRepository.setEnabled("sched-allday", false)
        assertFalse(scheduleRepository.getAll().single().enabled)

        scheduleRepository.delete("sched-allday")
        assertTrue(scheduleRepository.getAll().isEmpty())
    }

    @Test
    fun `alert log caps raw fields to 512 chars and 10 lines and prunes every 25 inserts`() = runTest {
        val now = Instant.parse("2026-12-30T12:00:00Z")
        clockProvider.currentInstant = now

        val oversized = "x".repeat(800)
        val lines15 = (1..15).map { idx -> "Line $idx: " + "y".repeat(600) }
        alertLogRepository.append(
            entry = AlertLogEntry(
                timestampMs = now.toEpochMilli(),
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = null,
                cameraNameSnapshot = null,
                scheduleId = null,
                outcome = AlertOutcome.UNMATCHED_TAPO_NOTIFICATION,
                reasonDetail = "Unmatched",
                rawTitle = oversized,
                rawText = oversized,
                rawBigText = oversized,
                rawSubText = oversized,
                rawTextLinesJson = Json.encodeToString(lines15)
            ),
            maxEntries = 10,
            retentionDays = 30
        )

        val stored = alertLogRepository.observeLogs().first().single()
        assertEquals(512, stored.rawTitle?.length)
        assertEquals(512, stored.rawText?.length)
        assertEquals(512, stored.rawBigText?.length)
        assertEquals(512, stored.rawSubText?.length)
        val decodedLines = Json.decodeFromString<List<String>>(stored.rawTextLinesJson!!)
        assertEquals(10, decodedLines.size)
        assertTrue(decodedLines.all { it.length == 512 })

        // Inserts 2..24 do NOT trigger throttled pruning yet (still > maxEntries=10)
        val oldTimestampMs = now.minus(40, ChronoUnit.DAYS).toEpochMilli()
        for (i in 2..24) {
            alertLogRepository.append(
                entry = AlertLogEntry(
                    timestampMs = if (i <= 5) oldTimestampMs else now.plusSeconds(i.toLong()).toEpochMilli(),
                    triggerType = TriggerType.ONVIF_MOTION,
                    cameraId = null,
                    cameraNameSnapshot = null,
                    scheduleId = null,
                    outcome = AlertOutcome.SUPPRESSED_SCHEDULE_INACTIVE,
                    reasonDetail = "Entry $i",
                    rawTitle = null,
                    rawText = null,
                    rawBigText = null,
                    rawSubText = null,
                    rawTextLinesJson = null
                ),
                maxEntries = 10,
                retentionDays = 30
            )
        }
        assertEquals(24, database.alertLogDao().count())

        // 25th insert triggers retention + maxEntries pruning
        alertLogRepository.append(
            entry = AlertLogEntry(
                timestampMs = now.plusSeconds(25).toEpochMilli(),
                triggerType = TriggerType.ONVIF_MOTION,
                cameraId = null,
                cameraNameSnapshot = null,
                scheduleId = null,
                outcome = AlertOutcome.WOKE_SCREEN,
                reasonDetail = "Entry 25",
                rawTitle = null,
                rawText = null,
                rawBigText = null,
                rawSubText = null,
                rawTextLinesJson = null
            ),
            maxEntries = 10,
            retentionDays = 30
        )

        val afterPrune = alertLogRepository.observeLogs(limit = 100).first()
        assertEquals(10, afterPrune.size)
        assertTrue(afterPrune.none { it.timestampMs == oldTimestampMs })
        assertEquals("Entry 25", afterPrune.first().reasonDetail)

        alertLogRepository.clearAll()
        assertEquals(0, database.alertLogDao().count())
    }

    @Test
    fun `DataStore user preferences round-trips all fields and clamps debounce`() = runTest {
        assertEquals(UserPreferences(), preferencesRepository.current())

        val customGrid = FullscreenGridConfig(
            preset = GridLayoutPreset.GRID_3_FOCUS,
            slots = listOf(
                GridSlotConfig(0, "cam-2"),
                GridSlotConfig(1, "cam-1"),
                GridSlotConfig(2, "cam-3"),
                GridSlotConfig(3, null)
            ),
            tileScaleMode = TileScaleMode.FILL_CROP,
            preferImmersiveOnSplit = true
        )

        preferencesRepository.update { prefs ->
            prefs.copy(
                monitoringEnabled = false,
                tapoPackageName = "com.android.shell",
                triggerDebounceSeconds = 999, // should clamp to 60
                holdCpuWakeLockWhileMonitoring = true,
                defaultSplitAutoAudioCameraId = "cam-2",
                alertLogMaxEntries = 250,
                alertLogRetentionDays = 14,
                logIgnoredTapoSummaries = true,
                fullscreenGridConfig = customGrid
            )
        }

        val updated = preferencesRepository.current()
        assertFalse(updated.monitoringEnabled)
        assertEquals("com.android.shell", updated.tapoPackageName)
        assertEquals(60, updated.triggerDebounceSeconds)
        assertTrue(updated.holdCpuWakeLockWhileMonitoring)
        assertEquals("cam-2", updated.defaultSplitAutoAudioCameraId)
        assertEquals(250, updated.alertLogMaxEntries)
        assertEquals(14, updated.alertLogRetentionDays)
        assertTrue(updated.logIgnoredTapoSummaries)
        assertEquals(customGrid, updated.fullscreenGridConfig)

        // Clearing nullable defaultSplitAutoAudioCameraId removes the preference cleanly
        preferencesRepository.update {
            it.copy(
                defaultSplitAutoAudioCameraId = null,
                triggerDebounceSeconds = 0,
                fullscreenGridConfig = FullscreenGridConfig()
            )
        }
        val cleared = preferencesRepository.current()
        assertNull(cleared.defaultSplitAutoAudioCameraId)
        assertEquals(1, cleared.triggerDebounceSeconds)
        assertEquals(FullscreenGridConfig(), cleared.fullscreenGridConfig)
    }
}

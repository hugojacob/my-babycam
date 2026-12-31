/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.babycam.core.data.FakeClockProvider
import com.babycam.core.data.FakeKeyStoreProvider
import com.babycam.core.data.TestFixtures
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.data.repository.DataStoreUserPreferencesRepository
import com.babycam.core.data.repository.RoomCameraRepository
import com.babycam.core.data.repository.RoomScheduleRepository
import com.babycam.core.data.security.AndroidKeystoreCredentialVault
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import java.io.File
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConfigBackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: BabyCamDatabase
    private lateinit var keyStoreProvider: FakeKeyStoreProvider
    private lateinit var credentialVault: AndroidKeystoreCredentialVault
    private lateinit var clockProvider: FakeClockProvider
    private lateinit var cameraRepository: RoomCameraRepository
    private lateinit var scheduleRepository: RoomScheduleRepository
    private lateinit var preferencesRepository: DataStoreUserPreferencesRepository
    private lateinit var backupManager: ConfigBackupManager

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

        val dsFile = File(tempFolder.newFolder("ds"), "backup_prefs.preferences_pb")
        preferencesRepository = DataStoreUserPreferencesRepository(
            PreferenceDataStoreFactory.create(produceFile = { dsFile })
        )

        backupManager = ConfigBackupManager(
            database = database,
            cameraRepository = cameraRepository,
            scheduleRepository = scheduleRepository,
            preferencesRepository = preferencesRepository,
            credentialVault = credentialVault,
            clockProvider = clockProvider
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `redacted export omits credentials and merge import preserves existing credentials`() = runTest {
        val cam1 = TestFixtures.camera(id = "cam-1", host = "192.168.1.50", onvifPort = 2020)
        val cam2 = TestFixtures.camera(id = "cam-2", displayName = "Playroom", host = "192.168.1.51", onvifPort = 2020, sortOrder = 1)
        cameraRepository.upsert(cam1, plainPassword = "keep-this-password")
        cameraRepository.upsert(cam2, plainPassword = "cam2-password")
        scheduleRepository.upsert(TestFixtures.schedule(id = "sched-1", cameraId = "cam-1"))
        preferencesRepository.update { it.copy(defaultSplitAutoAudioCameraId = "cam-1", triggerDebounceSeconds = 15) }

        val exportedJson = backupManager.exportJson(includeEncryptedPasswords = false).getOrThrow()
        assertFalse(exportedJson.contains("keep-this-password"))
        assertTrue(exportedJson.contains("\"mode\": \"REDACTED\""))

        // Delete cam-2 locally so cam-2 is re-imported without a password, while cam-1 keeps its stored credential
        cameraRepository.delete("cam-2")

        val preview = backupManager.parseAndValidateImport(exportedJson.toByteArray()).getOrThrow()
        assertFalse(preview.isEncrypted)
        assertEquals(2, preview.cameras.size)
        assertEquals(1, preview.schedules.size)
        assertEquals("cam-1", preview.appPreferences.defaultSplitAutoAudioCameraId)

        val result = backupManager.applyImport(preview, ImportMode.MERGE).getOrThrow()
        assertEquals(listOf("cam-2"), result.camerasRequiringPasswordReentry)

        // Existing cam-1 credential MUST remain untouched
        assertEquals(CredentialReadResult.Found("keep-this-password"), credentialVault.readPassword("cam-1"))
        assertFalse(cameraRepository.getById("cam-1")!!.requiresPasswordReentry)
        assertTrue(cameraRepository.getById("cam-1")!!.hasStoredPassword)

        // Re-imported cam-2 has no password and is flagged for password re-entry
        assertEquals(CredentialReadResult.Missing, credentialVault.readPassword("cam-2"))
        assertTrue(cameraRepository.getById("cam-2")!!.requiresPasswordReentry)
        assertFalse(cameraRepository.getById("cam-2")!!.hasStoredPassword)
    }

    @Test
    fun `encrypted export round-trips passwords with PBKDF2 310k and GCM AAD and rejects wrong passphrase or tampered header`() = runTest {
        val cam1 = TestFixtures.camera(id = "cam-1", host = "192.168.1.50")
        cameraRepository.upsert(cam1, plainPassword = "top-secret-password")

        val exportedJson = backupManager.exportJson(
            includeEncryptedPasswords = true,
            passphrase = "correct-horse-battery-staple"
        ).getOrThrow()
        assertFalse(exportedJson.contains("top-secret-password"))

        // Clear DB completely before importing
        cameraRepository.delete("cam-1")
        assertNull(cameraRepository.getById("cam-1"))

        // Wrong passphrase fails in memory
        val wrongPassResult = backupManager.parseAndValidateImport(
            exportedJson.toByteArray(),
            passphrase = "wrong-passphrase"
        )
        assertTrue(wrongPassResult.isFailure)
        assertNull(cameraRepository.getById("cam-1"))

        // Header tampering (changing exportedAtIso) fails GCM AAD check
        val tamperedJson = exportedJson.replace("2026-12-30T15:30:00Z", "2026-12-30T15:30:01Z")
        val tamperedResult = backupManager.parseAndValidateImport(
            tamperedJson.toByteArray(),
            passphrase = "correct-horse-battery-staple"
        )
        assertTrue(tamperedResult.isFailure)

        // Valid passphrase succeeds and restores credential
        val preview = backupManager.parseAndValidateImport(
            exportedJson.toByteArray(),
            passphrase = "correct-horse-battery-staple"
        ).getOrThrow()
        assertTrue(preview.isEncrypted)

        val importResult = backupManager.applyImport(preview, ImportMode.REPLACE).getOrThrow()
        assertTrue(importResult.camerasRequiringPasswordReentry.isEmpty())
        assertEquals(CredentialReadResult.Found("top-secret-password"), credentialVault.readPassword("cam-1"))
    }

    @Test
    fun `parseAndValidateImport accepts exact spec schema v1 JSON and clears dangling audio camera ID`() = runTest {
        val specJson = """
            {
              "schemaVersion": 1,
              "exportedAtIso": "2026-12-30T15:30:00Z",
              "appPreferences": {
                "monitoringEnabled": true,
                "tapoPackageName": "com.tplink.iot",
                "triggerDebounceSeconds": 10,
                "holdCpuWakeLockWhileMonitoring": false,
                "defaultSplitAutoAudioCameraId": "missing-cam-id",
                "alertLogMaxEntries": 500,
                "alertLogRetentionDays": 30,
                "logIgnoredTapoSummaries": false
              },
              "credentialBlock": {
                "mode": "REDACTED",
                "kdf": null,
                "saltBase64": null,
                "iterations": null,
                "ivBase64": null,
                "ciphertextBase64": null
              },
              "cameras": [
                {
                  "id": "cam-nursery-01",
                  "displayName": "Nursery Crib",
                  "enabled": true,
                  "host": "192.168.1.50",
                  "onvifPort": 2020,
                  "username": "cam_local",
                  "mainStreamUri": "rtsp://192.168.1.50:554/stream1",
                  "subStreamUri": "rtsp://192.168.1.50:554/stream2",
                  "mainProfileToken": "profile_1",
                  "subProfileToken": "profile_2",
                  "ptzSupported": true,
                  "ptzProfileToken": "profile_1",
                  "onvifMotionSupported": true,
                  "tapoCameraName": "Nursery",
                  "tapoAliases": ["Crib Cam"],
                  "tapoKeywords": ["baby crying", "cry detected"],
                  "tapoNegativeKeywords": ["not crying", "stopped crying", "crying detection"],
                  "sortOrder": 0,
                  "schedules": [
                    {
                      "id": "sched-night-01",
                      "name": "Weeknight Sleep",
                      "enabled": true,
                      "activeDays": ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY"],
                      "startTime": "20:30",
                      "endTime": "07:00",
                      "isAllDay": false,
                      "triggers": ["TAPO_BABY_CRY", "ONVIF_MOTION"]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val preview = backupManager.parseAndValidateImport(specJson.toByteArray()).getOrThrow()
        assertTrue(preview.clearedDanglingAudioCameraId)
        assertNull(preview.appPreferences.defaultSplitAutoAudioCameraId)
        assertEquals(1, preview.cameras.size)
        assertEquals(1, preview.schedules.size)
        assertEquals(LocalTime.of(20, 30), preview.schedules.single().startTime)
        assertEquals(
            setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY),
            preview.schedules.single().activeDays
        )
        assertEquals(setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION), preview.schedules.single().triggers)
    }

    @Test
    fun `parseAndValidateImport enforces size cap, schema, LAN rules, schedule rules, and debounce bounds`() = runTest {
        val baseCam = TestFixtures.camera(id = "cam-1", host = "192.168.1.50")
        cameraRepository.upsert(baseCam)
        val validJson = backupManager.exportJson(includeEncryptedPasswords = false).getOrThrow()

        // > 2 MB rejected
        val oversized = ByteArray(ConfigBackupManager.MAX_IMPORT_BYTES + 1) { ' '.code.toByte() }
        assertTrue(backupManager.parseAndValidateImport(oversized).isFailure)

        // Unknown JSON key rejected
        val unknownKey = validJson.replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"extraKey\": 123,")
        assertTrue(backupManager.parseAndValidateImport(unknownKey.toByteArray()).isFailure)

        // schemaVersion != 1 rejected
        val badSchema = validJson.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2")
        assertTrue(backupManager.parseAndValidateImport(badSchema.toByteArray()).isFailure)

        // Non-LAN WAN host & DNS hostname rejected
        val wanHost = validJson.replace("192.168.1.50", "8.8.8.8")
        assertTrue(backupManager.parseAndValidateImport(wanHost.toByteArray()).isFailure)
        val dnsHost = validJson.replace("192.168.1.50", "camera.local")
        assertTrue(backupManager.parseAndValidateImport(dnsHost.toByteArray()).isFailure)

        // Loopback rejected under default LanPolicy
        val loopbackHost = validJson.replace("192.168.1.50", "127.0.0.1")
        assertTrue(backupManager.parseAndValidateImport(loopbackHost.toByteArray()).isFailure)

        // Out-of-range debounce rejected
        val badDebounce = validJson.replace("\"triggerDebounceSeconds\": 10", "\"triggerDebounceSeconds\": 61")
        assertTrue(backupManager.parseAndValidateImport(badDebounce.toByteArray()).isFailure)

        // Blank tapoKeywords rejected
        val blankKeywords = validJson.replace("\"baby crying\"", "\"   \"")
        assertTrue(backupManager.parseAndValidateImport(blankKeywords.toByteArray()).isFailure)

        // Invalid schedule (startTime == endTime with isAllDay = false) rejected
        cameraRepository.upsert(baseCam)
        scheduleRepository.upsert(TestFixtures.schedule(id = "sched-1", cameraId = "cam-1"))
        val withScheduleJson = backupManager.exportJson(includeEncryptedPasswords = false).getOrThrow()
        val sameTimeInvalid = withScheduleJson.replace("\"endTime\": \"07:00\"", "\"endTime\": \"21:00\"")
        assertTrue(backupManager.parseAndValidateImport(sameTimeInvalid.toByteArray()).isFailure)
    }

    @Test
    fun `merge detects and deduplicates host-port collisions while preserving existing credentials`() = runTest {
        val localCam = TestFixtures.camera(id = "local-cam-id", displayName = "Local Nursery", host = "192.168.1.50", onvifPort = 2020)
        cameraRepository.upsert(localCam, plainPassword = "local-password")

        // Export from "another device" using a different ID for the same (192.168.1.50, 2020)
        val remoteJson = """
            {
              "schemaVersion": 1,
              "exportedAtIso": "2026-12-30T15:30:00Z",
              "appPreferences": {
                "monitoringEnabled": true,
                "tapoPackageName": "com.tplink.iot",
                "triggerDebounceSeconds": 20,
                "holdCpuWakeLockWhileMonitoring": false,
                "defaultSplitAutoAudioCameraId": "remote-cam-id",
                "alertLogMaxEntries": 500,
                "alertLogRetentionDays": 30,
                "logIgnoredTapoSummaries": false
              },
              "credentialBlock": { "mode": "REDACTED" },
              "cameras": [
                {
                  "id": "remote-cam-id",
                  "displayName": "Imported Nursery",
                  "enabled": true,
                  "host": "192.168.1.50",
                  "onvifPort": 2020,
                  "username": "cam_local",
                  "mainStreamUri": "rtsp://192.168.1.50:554/stream1",
                  "subStreamUri": "rtsp://192.168.1.50:554/stream2",
                  "tapoCameraName": "Nursery",
                  "tapoKeywords": ["baby crying"],
                  "schedules": [
                    {
                      "id": "remote-sched-1",
                      "name": "Nap",
                      "enabled": true,
                      "activeDays": ["MONDAY"],
                      "startTime": "12:00",
                      "endTime": "14:00",
                      "isAllDay": false,
                      "triggers": ["TAPO_BABY_CRY"]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val preview = backupManager.parseAndValidateImport(remoteJson.toByteArray()).getOrThrow()
        assertEquals(1, preview.mergeCollisions.size)
        assertEquals("local-cam-id", preview.mergeCollisions.single().existingCameraId)
        assertEquals("remote-cam-id", preview.mergeCollisions.single().importedCameraId)

        val result = backupManager.applyImport(preview, ImportMode.MERGE).getOrThrow()
        assertEquals(1, result.deduplicatedCollisionCount)
        assertTrue(result.camerasRequiringPasswordReentry.isEmpty())

        // Only 1 camera row exists (deduped onto local-cam-id), credential preserved, schedule remapped
        val allCams = cameraRepository.getAll()
        assertEquals(1, allCams.size)
        assertEquals("local-cam-id", allCams.single().id)
        assertEquals("Imported Nursery", allCams.single().displayName)
        assertEquals(CredentialReadResult.Found("local-password"), credentialVault.readPassword("local-cam-id"))

        val allSchedules = scheduleRepository.getAll()
        assertEquals(1, allSchedules.size)
        assertEquals("local-cam-id", allSchedules.single().cameraId)

        // defaultSplitAutoAudioCameraId was remapped to local-cam-id
        assertEquals("local-cam-id", preferencesRepository.current().defaultSplitAutoAudioCameraId)
        assertEquals(20, preferencesRepository.current().triggerDebounceSeconds)
    }

    @Test
    fun `replace deletes removed cameras cascading credentials and replaces schedules`() = runTest {
        val cam1 = TestFixtures.camera(id = "cam-1", host = "192.168.1.50")
        val cam2 = TestFixtures.camera(id = "cam-2", host = "192.168.1.51")
        cameraRepository.upsert(cam1, plainPassword = "pw1")
        cameraRepository.upsert(cam2, plainPassword = "pw2")
        scheduleRepository.upsert(TestFixtures.schedule(id = "old-sched-1", cameraId = "cam-1"))
        scheduleRepository.upsert(TestFixtures.schedule(id = "old-sched-2", cameraId = "cam-2"))
        preferencesRepository.update { it.copy(triggerDebounceSeconds = 25) }

        val replaceJson = """
            {
              "schemaVersion": 1,
              "exportedAtIso": "2026-12-30T16:00:00Z",
              "appPreferences": {
                "monitoringEnabled": false,
                "tapoPackageName": "com.tplink.iot",
                "triggerDebounceSeconds": 5,
                "holdCpuWakeLockWhileMonitoring": true,
                "defaultSplitAutoAudioCameraId": "cam-1",
                "alertLogMaxEntries": 100,
                "alertLogRetentionDays": 7,
                "logIgnoredTapoSummaries": true
              },
              "credentialBlock": { "mode": "REDACTED" },
              "cameras": [
                {
                  "id": "cam-1",
                  "displayName": "Nursery Replaced",
                  "enabled": true,
                  "host": "192.168.1.50",
                  "onvifPort": 2020,
                  "username": "cam_local",
                  "mainStreamUri": "rtsp://192.168.1.50:554/stream1",
                  "subStreamUri": "rtsp://192.168.1.50:554/stream2",
                  "tapoCameraName": "Nursery",
                  "tapoKeywords": ["baby crying"],
                  "schedules": [
                    {
                      "id": "new-sched-1",
                      "name": "All Day",
                      "enabled": true,
                      "activeDays": ["SATURDAY"],
                      "startTime": "00:00",
                      "endTime": "00:00",
                      "isAllDay": true,
                      "triggers": ["ONVIF_MOTION"]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val preview = backupManager.parseAndValidateImport(replaceJson.toByteArray()).getOrThrow()
        backupManager.applyImport(preview, ImportMode.REPLACE).getOrThrow()

        // cam-2 and its cascaded credential & schedule are gone
        assertEquals(listOf("cam-1"), cameraRepository.getAll().map { it.id })
        assertNull(database.cameraCredentialDao().getByCameraId("cam-2"))
        assertEquals(listOf("new-sched-1"), scheduleRepository.getAll().map { it.id })
        assertEquals(UserPreferences(
            monitoringEnabled = false,
            tapoPackageName = "com.tplink.iot",
            triggerDebounceSeconds = 5,
            holdCpuWakeLockWhileMonitoring = true,
            defaultSplitAutoAudioCameraId = "cam-1",
            alertLogMaxEntries = 100,
            alertLogRetentionDays = 7,
            logIgnoredTapoSummaries = true
        ), preferencesRepository.current())
    }
}

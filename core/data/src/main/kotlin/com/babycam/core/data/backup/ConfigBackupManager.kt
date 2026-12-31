/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.backup

import androidx.room.withTransaction
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.data.repository.EntityMappers
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.CredentialVault
import com.babycam.core.model.ScheduleRepository
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import com.babycam.core.model.UserPreferencesRepository
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LocalSubnetValidator
import java.security.SecureRandom
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ConfigBackupManager(
    private val database: BabyCamDatabase,
    private val cameraRepository: CameraRepository,
    private val scheduleRepository: ScheduleRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val credentialVault: CredentialVault,
    private val clockProvider: ClockProvider,
    private val lanPolicy: LanPolicy = LanPolicy(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    private val secureRandom = SecureRandom()

    private val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        prettyPrint = true
    }

    suspend fun exportJson(
        includeEncryptedPasswords: Boolean,
        passphrase: String? = null
    ): Result<String> = withContext(ioDispatcher) {
        runCatching {
            if (includeEncryptedPasswords && passphrase.isNullOrEmpty()) {
                throw IllegalArgumentException("Passphrase must not be empty for encrypted export")
            }

            val cameras = cameraRepository.getAll()
            val schedulesByCamera = scheduleRepository.getAll().groupBy { it.cameraId }
            val prefs = preferencesRepository.current()
            val exportedAtIso = DateTimeFormatter.ISO_INSTANT.format(clockProvider.now())

            val passwordMap = if (!includeEncryptedPasswords) {
                emptyMap()
            } else {
                linkedMapOf<String, String>().apply {
                    for (camera in cameras) {
                        when (val readResult = credentialVault.readPassword(camera.id)) {
                            is CredentialReadResult.Found -> put(camera.id, readResult.plainPassword)
                            CredentialReadResult.Missing -> Unit
                            is CredentialReadResult.Corrupted -> throw IllegalStateException(
                                "Cannot export encrypted passwords: credential for camera ${camera.id} is corrupted",
                                readResult.cause
                            )
                        }
                    }
                }
            }

            withContext(defaultDispatcher) {
                val credentialBlock = if (!includeEncryptedPasswords) {
                    BackupCredentialBlock(mode = MODE_REDACTED)
                } else {
                    encryptPasswordMap(
                        schemaVersion = SCHEMA_VERSION,
                        exportedAtIso = exportedAtIso,
                        passphrase = passphrase!!,
                        passwordMap = passwordMap
                    )
                }

                val backupCameras = cameras
                    .sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id })
                    .map { cam ->
                        val camSchedules = schedulesByCamera[cam.id].orEmpty().sortedBy { it.id }
                        BackupCamera(
                            id = cam.id,
                            displayName = cam.displayName,
                            enabled = cam.enabled,
                            host = cam.host,
                            onvifPort = cam.onvifPort,
                            username = cam.username,
                            mainStreamUri = cam.mainStreamUri,
                            subStreamUri = cam.subStreamUri,
                            mainProfileToken = cam.mainProfileToken,
                            subProfileToken = cam.subProfileToken,
                            ptzSupported = cam.ptzSupported,
                            ptzProfileToken = cam.ptzProfileToken,
                            ptzTimeoutSupported = cam.ptzTimeoutSupported,
                            ptzPanMin = cam.ptzPanMin,
                            ptzPanMax = cam.ptzPanMax,
                            ptzTiltMin = cam.ptzTiltMin,
                            ptzTiltMax = cam.ptzTiltMax,
                            onvifMotionSupported = cam.onvifMotionSupported,
                            tapoCameraName = cam.tapoCameraName,
                            tapoAliases = cam.tapoAliases,
                            tapoKeywords = cam.tapoKeywords,
                            tapoNegativeKeywords = cam.tapoNegativeKeywords,
                            sortOrder = cam.sortOrder,
                            schedules = camSchedules.map { s ->
                                BackupSchedule(
                                    id = s.id,
                                    name = s.name,
                                    enabled = s.enabled,
                                    activeDays = s.activeDays.sortedBy { it.value }.map { it.name },
                                    startTime = TIME_FORMATTER.format(s.startTime),
                                    endTime = TIME_FORMATTER.format(s.endTime),
                                    isAllDay = s.isAllDay,
                                    triggers = s.triggers.sortedBy { it.ordinal }.map { it.name }
                                )
                            }
                        )
                    }

                val backup = BabyCamBackupV1(
                    schemaVersion = SCHEMA_VERSION,
                    exportedAtIso = exportedAtIso,
                    appPreferences = BackupAppPreferences(
                        monitoringEnabled = prefs.monitoringEnabled,
                        tapoPackageName = prefs.tapoPackageName,
                        triggerDebounceSeconds = prefs.triggerDebounceSeconds,
                        holdCpuWakeLockWhileMonitoring = prefs.holdCpuWakeLockWhileMonitoring,
                        defaultSplitAutoAudioCameraId = prefs.defaultSplitAutoAudioCameraId,
                        alertLogMaxEntries = prefs.alertLogMaxEntries,
                        alertLogRetentionDays = prefs.alertLogRetentionDays,
                        logIgnoredTapoSummaries = prefs.logIgnoredTapoSummaries
                    ),
                    credentialBlock = credentialBlock,
                    cameras = backupCameras
                )

                json.encodeToString(backup)
            }
        }
    }

    suspend fun parseAndValidateImport(
        rawJsonBytes: ByteArray,
        passphrase: String? = null
    ): Result<BackupPreview> = withContext(defaultDispatcher) {
        runCatching {
            if (rawJsonBytes.size > MAX_IMPORT_BYTES) {
                throw IllegalArgumentException(
                    "Backup file exceeds ${MAX_IMPORT_BYTES / (1024 * 1024)} MB limit (${rawJsonBytes.size} bytes)"
                )
            }

            val rawJson = rawJsonBytes.toString(Charsets.UTF_8)
            val backup = json.decodeFromString<BabyCamBackupV1>(rawJson)

            if (backup.schemaVersion != SCHEMA_VERSION) {
                throw IllegalArgumentException("Unsupported schemaVersion: ${backup.schemaVersion}")
            }
            if (backup.exportedAtIso.isBlank()) {
                throw IllegalArgumentException("exportedAtIso must not be blank")
            }
            Instant.parse(backup.exportedAtIso)

            val rawPrefs = backup.appPreferences
            if (rawPrefs.tapoPackageName.isBlank()) {
                throw IllegalArgumentException("tapoPackageName must not be blank")
            }
            if (rawPrefs.triggerDebounceSeconds !in 1..60) {
                throw IllegalArgumentException(
                    "triggerDebounceSeconds must be in 1..60, was ${rawPrefs.triggerDebounceSeconds}"
                )
            }
            if (rawPrefs.alertLogMaxEntries <= 0) {
                throw IllegalArgumentException("alertLogMaxEntries must be > 0")
            }
            if (rawPrefs.alertLogRetentionDays < 0) {
                throw IllegalArgumentException("alertLogRetentionDays must be >= 0")
            }

            val seenCameraIds = hashSetOf<String>()
            val seenHostPorts = hashSetOf<Pair<String, Int>>()
            val seenScheduleIds = hashSetOf<String>()

            val domainCameras = mutableListOf<CameraConfig>()
            val domainSchedules = mutableListOf<CameraSchedule>()

            for (cam in backup.cameras) {
                if (cam.id.isBlank()) {
                    throw IllegalArgumentException("Camera id must not be blank")
                }
                if (!seenCameraIds.add(cam.id)) {
                    throw IllegalArgumentException("Duplicate camera id: ${cam.id}")
                }
                if (cam.displayName.isBlank()) {
                    throw IllegalArgumentException("Camera displayName must not be blank for ${cam.id}")
                }
                if (cam.onvifPort !in 1..65535) {
                    throw IllegalArgumentException("Invalid onvifPort ${cam.onvifPort} for ${cam.id}")
                }
                if (!seenHostPorts.add(cam.host to cam.onvifPort)) {
                    throw IllegalArgumentException(
                        "Duplicate (host, onvifPort) in backup: ${cam.host}:${cam.onvifPort}"
                    )
                }
                if (!LocalSubnetValidator.isAllowedLanHost(cam.host, lanPolicy)) {
                    throw IllegalArgumentException("Non-LAN or invalid host rejected: ${cam.host}")
                }
                LocalSubnetValidator.validateLanRtspUri(cam.mainStreamUri, lanPolicy).getOrThrow()
                LocalSubnetValidator.validateLanRtspUri(cam.subStreamUri, lanPolicy).getOrThrow()

                if (cam.tapoCameraName.isBlank()) {
                    throw IllegalArgumentException("tapoCameraName must not be blank for ${cam.id}")
                }
                if (cam.tapoKeywords.isEmpty() || cam.tapoKeywords.any { it.isBlank() }) {
                    throw IllegalArgumentException("tapoKeywords must contain non-blank entries for ${cam.id}")
                }

                for (sched in cam.schedules) {
                    if (sched.id.isBlank()) {
                        throw IllegalArgumentException("Schedule id must not be blank for camera ${cam.id}")
                    }
                    if (!seenScheduleIds.add(sched.id)) {
                        throw IllegalArgumentException("Duplicate schedule id: ${sched.id}")
                    }
                    if (sched.name.isBlank()) {
                        throw IllegalArgumentException("Schedule name must not be blank for ${sched.id}")
                    }

                    val activeDays = sched.activeDays.mapTo(linkedSetOf()) { dayStr ->
                        DayOfWeek.valueOf(dayStr.trim().uppercase())
                    }
                    val triggers = sched.triggers.mapTo(linkedSetOf()) { triggerStr ->
                        TriggerType.valueOf(triggerStr.trim().uppercase())
                    }
                    val startTime = LocalTime.parse(sched.startTime, TIME_FORMATTER)
                    val endTime = LocalTime.parse(sched.endTime, TIME_FORMATTER)

                    val domainSchedule = CameraSchedule(
                        id = sched.id,
                        cameraId = cam.id,
                        name = sched.name,
                        enabled = sched.enabled,
                        activeDays = activeDays,
                        startTime = startTime,
                        endTime = endTime,
                        isAllDay = sched.isAllDay,
                        triggers = triggers
                    )
                    if (!domainSchedule.isStructurallyValid()) {
                        throw IllegalArgumentException(
                            "Invalid schedule ${sched.id}: requires activeDays, triggers, and startTime != endTime unless isAllDay"
                        )
                    }
                    domainSchedules += domainSchedule
                }

                domainCameras += CameraConfig(
                    id = cam.id,
                    displayName = cam.displayName,
                    enabled = cam.enabled,
                    host = cam.host,
                    onvifPort = cam.onvifPort,
                    username = cam.username,
                    hasStoredPassword = false,
                    requiresPasswordReentry = false,
                    clockOffsetMs = 0L,
                    mainStreamUri = cam.mainStreamUri,
                    subStreamUri = cam.subStreamUri,
                    mainProfileToken = cam.mainProfileToken,
                    subProfileToken = cam.subProfileToken,
                    ptzSupported = cam.ptzSupported,
                    ptzProfileToken = cam.ptzProfileToken,
                    ptzTimeoutSupported = cam.ptzTimeoutSupported,
                    ptzPanMin = cam.ptzPanMin,
                    ptzPanMax = cam.ptzPanMax,
                    ptzTiltMin = cam.ptzTiltMin,
                    ptzTiltMax = cam.ptzTiltMax,
                    onvifMotionSupported = cam.onvifMotionSupported,
                    tapoCameraName = cam.tapoCameraName,
                    tapoAliases = cam.tapoAliases,
                    tapoKeywords = cam.tapoKeywords,
                    tapoNegativeKeywords = cam.tapoNegativeKeywords,
                    sortOrder = cam.sortOrder
                )
            }

            // Decrypt credentialBlock in memory BEFORE touching Room
            val (isEncrypted, decryptedPasswords) = when (backup.credentialBlock.mode) {
                MODE_REDACTED -> false to emptyMap()
                MODE_ENCRYPTED_AES_GCM, MODE_ENCRYPTED_LEGACY_ALIAS -> {
                    if (passphrase.isNullOrEmpty()) {
                        throw IllegalArgumentException("Passphrase is required to decrypt backup credentials")
                    }
                    val decrypted = decryptPasswordMap(
                        schemaVersion = backup.schemaVersion,
                        exportedAtIso = backup.exportedAtIso,
                        block = backup.credentialBlock,
                        passphrase = passphrase
                    )
                    true to decrypted
                }

                else -> throw IllegalArgumentException(
                    "Unsupported credentialBlock mode: ${backup.credentialBlock.mode}"
                )
            }

            val rawDefaultAudioId = rawPrefs.defaultSplitAutoAudioCameraId
            val danglingCleared = rawDefaultAudioId != null && rawDefaultAudioId !in seenCameraIds
            val sanitizedPrefs = UserPreferences(
                monitoringEnabled = rawPrefs.monitoringEnabled,
                tapoPackageName = rawPrefs.tapoPackageName,
                triggerDebounceSeconds = rawPrefs.triggerDebounceSeconds,
                holdCpuWakeLockWhileMonitoring = rawPrefs.holdCpuWakeLockWhileMonitoring,
                defaultSplitAutoAudioCameraId = if (danglingCleared) null else rawDefaultAudioId,
                alertLogMaxEntries = rawPrefs.alertLogMaxEntries,
                alertLogRetentionDays = rawPrefs.alertLogRetentionDays,
                logIgnoredTapoSummaries = rawPrefs.logIgnoredTapoSummaries
            )

            val existingCameras = withContext(ioDispatcher) { cameraRepository.getAll() }
            val existingByHostPort = existingCameras.associateBy { it.host to it.onvifPort }
            val collisions = domainCameras.mapNotNull { imported ->
                val existing = existingByHostPort[imported.host to imported.onvifPort]
                if (existing != null && existing.id != imported.id) {
                    MergeCollision(
                        importedCameraId = imported.id,
                        importedDisplayName = imported.displayName,
                        existingCameraId = existing.id,
                        existingDisplayName = existing.displayName,
                        host = imported.host,
                        onvifPort = imported.onvifPort
                    )
                } else {
                    null
                }
            }

            BackupPreview(
                schemaVersion = backup.schemaVersion,
                exportedAtIso = backup.exportedAtIso,
                appPreferences = sanitizedPrefs,
                cameras = domainCameras,
                schedules = domainSchedules,
                isEncrypted = isEncrypted,
                mergeCollisions = collisions,
                clearedDanglingAudioCameraId = danglingCleared,
                decryptedPasswords = decryptedPasswords
            )
        }
    }

    suspend fun applyImport(
        preview: BackupPreview,
        mode: ImportMode
    ): Result<ImportResult> = withContext(ioDispatcher) {
        runCatching {
            val cameraDao = database.cameraDao()
            val credentialDao = database.cameraCredentialDao()
            val scheduleDao = database.cameraScheduleDao()

            val reentryRequiredIds = mutableListOf<String>()
            var deduplicatedCollisions = 0
            var finalPreferences = preview.appPreferences

            database.withTransaction {
                val existingRows = cameraDao.getAllWithCredentialStatus()
                val existingByHostPort = existingRows.associateBy { it.camera.host to it.camera.onvifPort }
                val schedulesByCameraId = preview.schedules.groupBy { it.cameraId }

                when (mode) {
                    ImportMode.MERGE -> {
                        val idRemap = linkedMapOf<String, String>()
                        for (importedCam in preview.cameras) {
                            val hostPortCollision = existingByHostPort[importedCam.host to importedCam.onvifPort]
                            val targetId = if (hostPortCollision != null && hostPortCollision.camera.id != importedCam.id) {
                                deduplicatedCollisions++
                                hostPortCollision.camera.id
                            } else {
                                importedCam.id
                            }
                            idRemap[importedCam.id] = targetId
                        }

                        val remappedDefaultAudioId = preview.appPreferences.defaultSplitAutoAudioCameraId?.let {
                            idRemap[it] ?: it
                        }
                        finalPreferences = preview.appPreferences.copy(
                            defaultSplitAutoAudioCameraId = remappedDefaultAudioId
                        )

                        for (importedCam in preview.cameras) {
                            val targetId = idRemap.getValue(importedCam.id)
                            val plainPassword = preview.decryptedPasswords[importedCam.id]
                            val existingHasCred = credentialDao.exists(targetId)
                            val reentryRequired = plainPassword == null && !existingHasCred
                            if (reentryRequired) {
                                reentryRequiredIds += targetId
                            }

                            val targetCamera = importedCam.copy(
                                id = targetId,
                                requiresPasswordReentry = reentryRequired
                            )
                            cameraDao.upsert(EntityMappers.toEntity(targetCamera))

                            if (plainPassword != null) {
                                credentialVault.savePassword(targetId, plainPassword)
                            }

                            for (schedule in schedulesByCameraId[importedCam.id].orEmpty()) {
                                scheduleDao.upsert(
                                    EntityMappers.toEntity(schedule.copy(cameraId = targetId))
                                )
                            }
                        }
                    }

                    ImportMode.REPLACE -> {
                        val importedIds = preview.cameras.mapTo(hashSetOf()) { it.id }
                        val removedIds = existingRows
                            .map { it.camera.id }
                            .filter { it !in importedIds }
                        if (removedIds.isNotEmpty()) {
                            // ON DELETE CASCADE automatically purges camera_credentials & camera_schedules
                            cameraDao.deleteByIds(removedIds)
                        }

                        for (importedCam in preview.cameras) {
                            val plainPassword = preview.decryptedPasswords[importedCam.id]
                            val existingHasCred = credentialDao.exists(importedCam.id)
                            val reentryRequired = plainPassword == null && !existingHasCred
                            if (reentryRequired) {
                                reentryRequiredIds += importedCam.id
                            }

                            val targetCamera = importedCam.copy(
                                requiresPasswordReentry = reentryRequired
                            )
                            cameraDao.upsert(EntityMappers.toEntity(targetCamera))

                            if (plainPassword != null) {
                                credentialVault.savePassword(importedCam.id, plainPassword)
                            }

                            val importedSchedules = schedulesByCameraId[importedCam.id].orEmpty()
                            if (importedSchedules.isEmpty()) {
                                scheduleDao.deleteAllForCamera(importedCam.id)
                            } else {
                                scheduleDao.deleteRemovedForCamera(
                                    cameraId = importedCam.id,
                                    keepScheduleIds = importedSchedules.map { it.id }
                                )
                                for (schedule in importedSchedules) {
                                    scheduleDao.upsert(EntityMappers.toEntity(schedule))
                                }
                            }
                        }
                    }
                }
            }

            // Update DataStore ONLY after Room transaction commits successfully (preserving device-local grid layout)
            preferencesRepository.update { existing ->
                finalPreferences.copy(fullscreenGridConfig = existing.fullscreenGridConfig)
            }

            ImportResult(
                mode = mode,
                importedCamerasCount = preview.cameras.size,
                importedSchedulesCount = preview.schedules.size,
                camerasRequiringPasswordReentry = reentryRequiredIds,
                deduplicatedCollisionCount = deduplicatedCollisions
            )
        }
    }

    private fun encryptPasswordMap(
        schemaVersion: Int,
        exportedAtIso: String,
        passphrase: String,
        passwordMap: Map<String, String>
    ): BackupCredentialBlock {
        val salt = ByteArray(SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }

        val encoder = Base64.getEncoder()
        val saltBase64 = encoder.encodeToString(salt)
        val ivBase64 = encoder.encodeToString(iv)

        val aad = canonicalHeaderAad(
            schemaVersion = schemaVersion,
            exportedAtIso = exportedAtIso,
            mode = MODE_ENCRYPTED_AES_GCM,
            kdf = KDF_PBKDF2_SHA256,
            iterations = PBKDF2_ITERATIONS,
            saltBase64 = saltBase64
        )

        val key = deriveAesKey(passphrase, salt, PBKDF2_ITERATIONS)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))

        val plaintext = json.encodeToString(passwordMap).toByteArray(Charsets.UTF_8)
        val ciphertext = cipher.doFinal(plaintext)

        return BackupCredentialBlock(
            mode = MODE_ENCRYPTED_AES_GCM,
            kdf = KDF_PBKDF2_SHA256,
            saltBase64 = saltBase64,
            iterations = PBKDF2_ITERATIONS,
            ivBase64 = ivBase64,
            ciphertextBase64 = encoder.encodeToString(ciphertext)
        )
    }

    private fun decryptPasswordMap(
        schemaVersion: Int,
        exportedAtIso: String,
        block: BackupCredentialBlock,
        passphrase: String
    ): Map<String, String> {
        if (block.kdf != KDF_PBKDF2_SHA256) {
            throw IllegalArgumentException("Unsupported KDF: ${block.kdf}")
        }
        val iterations = block.iterations
            ?: throw IllegalArgumentException("Missing PBKDF2 iterations")
        if (iterations != PBKDF2_ITERATIONS) {
            throw IllegalArgumentException("Unsupported PBKDF2 iterations: $iterations")
        }

        val saltBase64 = block.saltBase64
            ?: throw IllegalArgumentException("Missing saltBase64")
        val ivBase64 = block.ivBase64
            ?: throw IllegalArgumentException("Missing ivBase64")
        val ciphertextBase64 = block.ciphertextBase64
            ?: throw IllegalArgumentException("Missing ciphertextBase64")

        val decoder = Base64.getDecoder()
        val salt = decoder.decode(saltBase64)
        if (salt.size != SALT_LENGTH_BYTES) {
            throw IllegalArgumentException("Invalid salt length: ${salt.size}")
        }
        val iv = decoder.decode(ivBase64)
        if (iv.size != GCM_IV_LENGTH_BYTES) {
            throw IllegalArgumentException("Invalid IV length: ${iv.size}")
        }
        val ciphertext = decoder.decode(ciphertextBase64)

        val aad = canonicalHeaderAad(
            schemaVersion = schemaVersion,
            exportedAtIso = exportedAtIso,
            mode = block.mode,
            kdf = block.kdf,
            iterations = iterations,
            saltBase64 = saltBase64
        )

        val key = deriveAesKey(passphrase, salt, iterations)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))

        val plainBytes = cipher.doFinal(ciphertext)
        return json.decodeFromString<Map<String, String>>(plainBytes.toString(Charsets.UTF_8))
    }

    private fun deriveAesKey(
        passphrase: String,
        salt: ByteArray,
        iterations: Int
    ): SecretKey {
        val factory = SecretKeyFactory.getInstance(KDF_PBKDF2_SHA256)
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, AES_KEY_SIZE_BITS)
        return try {
            val encoded = factory.generateSecret(spec).encoded
            SecretKeySpec(encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun canonicalHeaderAad(
        schemaVersion: Int,
        exportedAtIso: String,
        mode: String,
        kdf: String,
        iterations: Int,
        saltBase64: String
    ): String = "$schemaVersion|$exportedAtIso|$mode|$kdf|$iterations|$saltBase64"

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_IMPORT_BYTES = 2 * 1024 * 1024

        const val MODE_REDACTED = "REDACTED"
        const val MODE_ENCRYPTED_AES_GCM = "ENCRYPTED_AES_GCM"
        private const val MODE_ENCRYPTED_LEGACY_ALIAS = "ENCRYPTED"

        const val KDF_PBKDF2_SHA256 = "PBKDF2WithHmacSHA256"
        const val PBKDF2_ITERATIONS = 310_000

        private const val SALT_LENGTH_BYTES = 16
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val AES_KEY_SIZE_BITS = 256
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"

        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}

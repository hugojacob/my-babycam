/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data

import com.babycam.core.data.security.KeyStoreProvider
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.TriggerType
import java.security.KeyStoreException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal class FakeKeyStoreProvider : KeyStoreProvider {
    private val keys = mutableMapOf<String, SecretKey>()
    var corrupted: Boolean = false
    var generationCount: Int = 0
        private set

    override fun getSecretKey(alias: String): SecretKey? {
        if (corrupted) {
            throw KeyStoreException("Simulated Keystore corruption for $alias")
        }
        return keys[alias]
    }

    override fun generateSecretKey(alias: String): SecretKey {
        corrupted = false
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        val key = keyGen.generateKey()
        keys[alias] = key
        generationCount++
        return key
    }

    override fun deleteKey(alias: String) {
        keys.remove(alias)
    }

    fun simulateKeyLoss(alias: String) {
        keys.remove(alias)
    }

    fun simulateCorruption() {
        corrupted = true
    }

    fun replaceWithDifferentKey(alias: String) {
        corrupted = false
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        keys[alias] = keyGen.generateKey()
    }
}

internal class FakeClockProvider(
    var currentInstant: Instant = Instant.parse("2026-12-30T15:30:00Z"),
    var currentZoneId: ZoneId = ZoneId.of("UTC")
) : ClockProvider {
    override fun now(): Instant = currentInstant
    override fun zoneId(): ZoneId = currentZoneId
}

internal object TestFixtures {
    fun camera(
        id: String = "cam-nursery-01",
        displayName: String = "Nursery Crib",
        enabled: Boolean = true,
        host: String = "192.168.1.50",
        onvifPort: Int = 2020,
        username: String = "cam_local",
        hasStoredPassword: Boolean = false,
        requiresPasswordReentry: Boolean = false,
        sortOrder: Int = 0
    ): CameraConfig = CameraConfig(
        id = id,
        displayName = displayName,
        enabled = enabled,
        host = host,
        onvifPort = onvifPort,
        username = username,
        hasStoredPassword = hasStoredPassword,
        requiresPasswordReentry = requiresPasswordReentry,
        clockOffsetMs = 0L,
        mainStreamUri = "rtsp://$host:554/stream1",
        subStreamUri = "rtsp://$host:554/stream2",
        mainProfileToken = "profile_1",
        subProfileToken = "profile_2",
        ptzSupported = true,
        ptzProfileToken = "profile_1",
        ptzTimeoutSupported = true,
        onvifMotionSupported = true,
        tapoCameraName = displayName,
        tapoAliases = listOf("Crib Cam"),
        sortOrder = sortOrder
    )

    fun schedule(
        id: String = "sched-night-01",
        cameraId: String = "cam-nursery-01",
        name: String = "Night Sleep",
        enabled: Boolean = true,
        activeDays: Set<DayOfWeek> = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY),
        startTime: LocalTime = LocalTime.of(21, 0),
        endTime: LocalTime = LocalTime.of(7, 0),
        isAllDay: Boolean = false,
        triggers: Set<TriggerType> = setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION)
    ): CameraSchedule = CameraSchedule(
        id = id,
        cameraId = cameraId,
        name = name,
        enabled = enabled,
        activeDays = activeDays,
        startTime = startTime,
        endTime = endTime,
        isAllDay = isAllDay,
        triggers = triggers
    )
}

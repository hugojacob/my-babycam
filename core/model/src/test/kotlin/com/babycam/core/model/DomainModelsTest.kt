/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalTime

class DomainModelsTest {

    @Test
    fun `CameraSchedule structural validation covers valid and invalid cases`() {
        val validSameDay = CameraSchedule(
            id = "s1",
            cameraId = "c1",
            name = "Nap",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(13, 0),
            endTime = LocalTime.of(15, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        assertTrue(validSameDay.isStructurallyValid())

        val validOvernight = validSameDay.copy(
            startTime = LocalTime.of(21, 0),
            endTime = LocalTime.of(7, 0)
        )
        assertTrue(validOvernight.isStructurallyValid())

        val validAllDayEqualTimes = validSameDay.copy(
            startTime = LocalTime.MIDNIGHT,
            endTime = LocalTime.MIDNIGHT,
            isAllDay = true
        )
        assertTrue(validAllDayEqualTimes.isStructurallyValid())

        val invalidEqualTimesNotAllDay = validSameDay.copy(
            startTime = LocalTime.of(10, 0),
            endTime = LocalTime.of(10, 0),
            isAllDay = false
        )
        assertFalse(invalidEqualTimesNotAllDay.isStructurallyValid())

        val invalidEmptyDays = validSameDay.copy(activeDays = emptySet())
        assertFalse(invalidEmptyDays.isStructurallyValid())

        val invalidEmptyTriggers = validSameDay.copy(triggers = emptySet())
        assertFalse(invalidEmptyTriggers.isStructurallyValid())
    }

    @Test
    fun `CameraConfig defaults and E2 E3 exclusions hold`() {
        val cam = CameraConfig(
            id = "cam-1",
            displayName = "Nursery",
            enabled = true,
            host = "192.168.1.50",
            username = "admin",
            hasStoredPassword = true,
            mainStreamUri = "rtsp://192.168.1.50:554/stream1",
            subStreamUri = "rtsp://192.168.1.50:554/stream2"
        )
        assertEquals(2020, cam.onvifPort)
        assertTrue(cam.ptzTimeoutSupported)
        assertEquals(listOf("baby crying", "cry detected"), cam.tapoKeywords)
        assertEquals(listOf("not crying", "stopped crying", "crying detection"), cam.tapoNegativeKeywords)

        val camProps = CameraConfig::class.java.declaredFields.map { it.name.lowercase() }
        val schedProps = CameraSchedule::class.java.declaredFields.map { it.name.lowercase() }
        val prefProps = UserPreferences::class.java.declaredFields.map { it.name.lowercase() }
        val allPropNames = camProps + schedProps + prefProps

        assertFalse(allPropNames.any { "snooze" in it || "override" in it || "preset" in it || "tour" in it || "patrol" in it })

        val prefs = UserPreferences()
        assertTrue(prefs.monitoringEnabled)
        assertEquals("com.tplink.iot", prefs.tapoPackageName)
        assertEquals(10, prefs.triggerDebounceSeconds)
        assertFalse(prefs.holdCpuWakeLockWhileMonitoring)
        assertNull(prefs.defaultSplitAutoAudioCameraId)
        assertEquals(500, prefs.alertLogMaxEntries)
        assertEquals(30, prefs.alertLogRetentionDays)
        assertFalse(prefs.logIgnoredTapoSummaries)
        assertEquals(FullscreenGridConfig(), prefs.fullscreenGridConfig)
    }

    @Test
    fun `FullscreenGridConfig normalizes deduplicates and atomically swaps slots`() {
        val raw = FullscreenGridConfig(
            preset = GridLayoutPreset.GRID_2X2,
            slots = listOf(
                GridSlotConfig(0, "cam-1"),
                GridSlotConfig(1, "cam-1"), // duplicate -> cleared
                GridSlotConfig(2, "cam-disabled"), // disabled -> cleared
                GridSlotConfig(3, "cam-2"),
                GridSlotConfig(9, "cam-3") // out of bounds -> ignored
            ),
            tileScaleMode = TileScaleMode.FILL_CROP,
            preferImmersiveOnSplit = true
        )

        val normalized = raw.normalized(setOf("cam-1", "cam-2", "cam-3"))
        assertEquals(listOf("cam-1", null, null, "cam-2"), normalized.paddedSlotIds())

        // Assigning cam-2 into slot 0 atomically swaps slot 0 and slot 3
        val swappedAssign = normalized.assignSlot(0, "cam-2")
        assertEquals(listOf("cam-2", null, null, "cam-1"), swappedAssign.paddedSlotIds())

        // Explicit swapSlots exchanges two slots cleanly
        val swapped = swappedAssign.swapSlots(0, 1)
        assertEquals(listOf(null, "cam-2", null, "cam-1"), swapped.paddedSlotIds())
    }
}

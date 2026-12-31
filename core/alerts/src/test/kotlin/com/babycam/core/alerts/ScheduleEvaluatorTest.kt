/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.alerts

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.TriggerType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleEvaluatorTest {

    private val evaluator = ScheduleEvaluator()
    private val utcZone = ZoneId.of("UTC")
    private val nyZone = ZoneId.of("America/New_York")

    private fun baseCamera(id: String = "cam-1", enabled: Boolean = true) = CameraConfig(
        id = id,
        displayName = "Nursery",
        enabled = enabled,
        host = "192.168.1.50",
        username = "admin",
        hasStoredPassword = true,
        mainStreamUri = "rtsp://192.168.1.50:554/stream1",
        subStreamUri = "rtsp://192.168.1.50:554/stream2"
    )

    @ParameterizedTest(name = "same-day {0} -> expected {1}")
    @CsvSource(
        "2026-12-28T12:59:59, false", // Monday before start
        "2026-12-28T13:00:00, true",  // Monday exact start (inclusive)
        "2026-12-28T14:30:00, true",  // Monday inside
        "2026-12-28T15:00:00, false", // Monday exact end (exclusive)
        "2026-12-29T14:00:00, false"  // Tuesday not active
    )
    fun `same day schedule evaluates half-open interval`(isoLocal: String, expected: Boolean) {
        val schedule = CameraSchedule(
            id = "nap",
            cameraId = "cam-1",
            name = "Nap",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(13, 0),
            endTime = LocalTime.of(15, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        val instant = ZonedDateTime.of(LocalDateTime.parse(isoLocal), utcZone).toInstant()
        assertEquals(expected, evaluator.isScheduleActiveAt(schedule, instant, utcZone))
    }

    @Test
    fun `all day window covers full 24h including 23_59_59`() {
        val schedule = CameraSchedule(
            id = "all-day",
            cameraId = "cam-1",
            name = "24h",
            enabled = true,
            activeDays = setOf(DayOfWeek.WEDNESDAY),
            startTime = LocalTime.MIDNIGHT,
            endTime = LocalTime.MIDNIGHT,
            isAllDay = true,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        val wedLate = ZonedDateTime.of(2026, 12, 30, 23, 59, 59, 0, utcZone).toInstant()
        val thuEarly = ZonedDateTime.of(2026, 12, 31, 0, 0, 0, 0, utcZone).toInstant()

        assertTrue(evaluator.isScheduleActiveAt(schedule, wedLate, utcZone))
        assertFalse(evaluator.isScheduleActiveAt(schedule, thuEarly, utcZone))
    }

    @ParameterizedTest(name = "overnight Mon 21_00-07_00 at {0} -> {1}")
    @CsvSource(
        "2026-12-28T02:00:00, false", // Monday 02:00 (Sunday wasn't selected)
        "2026-12-28T20:59:59, false", // Monday before start
        "2026-12-28T21:00:00, true",  // Monday start
        "2026-12-29T02:00:00, true",  // Tuesday 02:00 (anchored to Monday)
        "2026-12-29T06:59:59, true",  // Tuesday just before end
        "2026-12-29T07:00:00, false"  // Tuesday exact end
    )
    fun `overnight window anchors to start day`(isoLocal: String, expected: Boolean) {
        val schedule = CameraSchedule(
            id = "night-mon",
            cameraId = "cam-1",
            name = "Mon Night",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(21, 0),
            endTime = LocalTime.of(7, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.ONVIF_MOTION)
        )
        val instant = ZonedDateTime.of(LocalDateTime.parse(isoLocal), utcZone).toInstant()
        assertEquals(expected, evaluator.isScheduleActiveAt(schedule, instant, utcZone))
    }

    @Test
    fun `sunday to monday wraparound stays active at Monday 03_00`() {
        val schedule = CameraSchedule(
            id = "sun-night",
            cameraId = "cam-1",
            name = "Sun Night",
            enabled = true,
            activeDays = setOf(DayOfWeek.SUNDAY),
            startTime = LocalTime.of(21, 0),
            endTime = LocalTime.of(7, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        // 2026-12-28 is Monday; previous day is Sunday 2026-12-27
        val mon3am = ZonedDateTime.of(2026, 12, 28, 3, 0, 0, 0, utcZone).toInstant()
        assertTrue(evaluator.isScheduleActiveAt(schedule, mon3am, utcZone))
    }

    @Test
    fun `structurally invalid and disabled schedules are inactive`() {
        val equalTimes = CameraSchedule(
            id = "bad-1",
            cameraId = "cam-1",
            name = "Bad",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(12, 0),
            endTime = LocalTime.of(12, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        val emptyDays = equalTimes.copy(id = "bad-2", endTime = LocalTime.of(13, 0), activeDays = emptySet())
        val emptyTriggers = equalTimes.copy(id = "bad-3", endTime = LocalTime.of(13, 0), triggers = emptySet())
        val disabled = equalTimes.copy(id = "off", endTime = LocalTime.of(13, 0), enabled = false)

        val mondayNoon = ZonedDateTime.of(2026, 12, 28, 12, 30, 0, 0, utcZone).toInstant()
        assertFalse(evaluator.isScheduleActiveAt(equalTimes, mondayNoon, utcZone))
        assertFalse(evaluator.isScheduleActiveAt(emptyDays, mondayNoon, utcZone))
        assertFalse(evaluator.isScheduleActiveAt(emptyTriggers, mondayNoon, utcZone))
        assertFalse(evaluator.isScheduleActiveAt(disabled, mondayNoon, utcZone))
    }

    @Test
    fun `DST spring forward keeps overnight window active and documents vanished 02_15-02_45 window`() {
        // US spring-forward: 2026-03-08 (Sunday), 02:00 jumps to 03:00
        val overnight = CameraSchedule(
            id = "dst-overnight",
            cameraId = "cam-1",
            name = "Sat Night",
            enabled = true,
            activeDays = setOf(DayOfWeek.SATURDAY),
            startTime = LocalTime.of(21, 0),
            endTime = LocalTime.of(7, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        val beforeJump = ZonedDateTime.of(2026, 3, 8, 1, 59, 0, 0, nyZone).toInstant()
        val afterJump = beforeJump.plusSeconds(120) // 03:01 EDT
        assertTrue(evaluator.isScheduleActiveAt(overnight, beforeJump, nyZone))
        assertTrue(evaluator.isScheduleActiveAt(overnight, afterJump, nyZone))

        // Window wholly inside skipped 02:00-03:00 hour has zero occurrences on spring-forward date
        val vanishedWindow = CameraSchedule(
            id = "vanished",
            cameraId = "cam-1",
            name = "Skipped Hour",
            enabled = true,
            activeDays = setOf(DayOfWeek.SUNDAY),
            startTime = LocalTime.of(2, 15),
            endTime = LocalTime.of(2, 45),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        // Check 01:55 EST and 03:05 EDT (the instant immediately bracketing the skipped hour)
        val at0155 = ZonedDateTime.of(2026, 3, 8, 1, 55, 0, 0, nyZone).toInstant()
        val at0305 = at0155.plusSeconds(600)
        assertFalse(evaluator.isScheduleActiveAt(vanishedWindow, at0155, nyZone))
        assertFalse(evaluator.isScheduleActiveAt(vanishedWindow, at0305, nyZone))
    }

    @Test
    fun `DST fall back keeps overnight window continuously active across repeated 01_00 hour`() {
        // US fall-back: 2026-11-01 (Sunday), 02:00 falls back to 01:00
        val overnight = CameraSchedule(
            id = "dst-fallback",
            cameraId = "cam-1",
            name = "Sat Night",
            enabled = true,
            activeDays = setOf(DayOfWeek.SATURDAY),
            startTime = LocalTime.of(21, 0),
            endTime = LocalTime.of(7, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        val first0130 = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, nyZone)
            .withEarlierOffsetAtOverlap().toInstant()
        val second0130 = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, nyZone)
            .withLaterOffsetAtOverlap().toInstant()

        assertTrue(evaluator.isScheduleActiveAt(overnight, first0130, nyZone))
        assertTrue(evaluator.isScheduleActiveAt(overnight, second0130, nyZone))
    }

    @Test
    fun `overlapping schedules union triggers and deterministically pick lowest id`() {
        val cam = baseCamera()
        val schedB = CameraSchedule(
            id = "sched-b",
            cameraId = "cam-1",
            name = "Evening Cry",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(18, 0),
            endTime = LocalTime.of(23, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        val schedA = CameraSchedule(
            id = "sched-a",
            cameraId = "cam-1",
            name = "Overlap Both",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(19, 0),
            endTime = LocalTime.of(22, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION)
        )
        val instant = ZonedDateTime.of(2026, 12, 28, 20, 0, 0, 0, utcZone).toInstant()

        // Both match TAPO_BABY_CRY -> deterministic minByOrNull { it.id } selects sched-a even if schedB comes first
        val cryRes = evaluator.evaluateForTrigger(
            camera = cam,
            schedules = listOf(schedB, schedA),
            triggerType = TriggerType.TAPO_BABY_CRY,
            now = instant,
            zoneId = utcZone
        )
        assertTrue(cryRes.isEligible)
        assertEquals("sched-a", cryRes.matchingScheduleId)

        // Only sched-a has ONVIF_MOTION -> union works
        val motionRes = evaluator.evaluateForTrigger(
            camera = cam,
            schedules = listOf(schedB, schedA),
            triggerType = TriggerType.ONVIF_MOTION,
            now = instant,
            zoneId = utcZone
        )
        assertTrue(motionRes.isEligible)
        assertEquals("sched-a", motionRes.matchingScheduleId)

        // Disabled camera is never eligible
        val disabledCamRes = evaluator.evaluateForTrigger(
            camera = baseCamera(enabled = false),
            schedules = listOf(schedB, schedA),
            triggerType = TriggerType.TAPO_BABY_CRY,
            now = instant,
            zoneId = utcZone
        )
        assertFalse(disabledCamRes.isEligible)
        assertNull(disabledCamRes.matchingScheduleId)
    }
}

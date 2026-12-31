/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.alerts

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.TriggerType
import java.time.Instant
import java.time.ZoneId

data class ScheduleEvaluationResult(
    val isEligible: Boolean,
    val matchingScheduleId: String? = null
)

class ScheduleEvaluator {

    fun isScheduleActiveAt(
        schedule: CameraSchedule,
        now: Instant,
        zoneId: ZoneId
    ): Boolean {
        if (!schedule.enabled) return false
        if (!schedule.isStructurallyValid()) return false

        val zoned = now.atZone(zoneId)
        val today = zoned.toLocalDate()
        val todayDow = today.dayOfWeek
        val yesterdayDow = today.minusDays(1).dayOfWeek
        val nowTime = zoned.toLocalTime()

        return when {
            schedule.isAllDay -> todayDow in schedule.activeDays
            schedule.startTime < schedule.endTime -> {
                todayDow in schedule.activeDays &&
                    !nowTime.isBefore(schedule.startTime) &&
                    nowTime.isBefore(schedule.endTime)
            }
            else -> {
                // Overnight window anchored to the start day
                (todayDow in schedule.activeDays && !nowTime.isBefore(schedule.startTime)) ||
                    (yesterdayDow in schedule.activeDays && nowTime.isBefore(schedule.endTime))
            }
        }
    }

    fun evaluateForTrigger(
        camera: CameraConfig,
        schedules: List<CameraSchedule>,
        triggerType: TriggerType,
        now: Instant,
        zoneId: ZoneId
    ): ScheduleEvaluationResult {
        if (!camera.enabled) return ScheduleEvaluationResult(isEligible = false)

        val winner = schedules
            .filter { schedule ->
                schedule.cameraId == camera.id &&
                    triggerType in schedule.triggers &&
                    isScheduleActiveAt(schedule, now, zoneId)
            }
            .minByOrNull { it.id }
            ?: return ScheduleEvaluationResult(isEligible = false)

        return ScheduleEvaluationResult(
            isEligible = true,
            matchingScheduleId = winner.id
        )
    }
}

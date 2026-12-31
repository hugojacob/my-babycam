/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.repository

import com.babycam.core.data.db.AlertLogEntity
import com.babycam.core.data.db.CameraEntity
import com.babycam.core.data.db.CameraScheduleEntity
import com.babycam.core.data.db.CameraWithCredentialStatus
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.TriggerType
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object EntityMappers {

    private const val BIT_TAPO_BABY_CRY = 1 shl 0
    private const val BIT_ONVIF_MOTION = 1 shl 1

    const val MAX_RAW_FIELD_CHARS = 512
    const val MAX_RAW_TEXT_LINES = 10

    private val json = Json { ignoreUnknownKeys = true }

    fun toDomain(row: CameraWithCredentialStatus): CameraConfig {
        val e = row.camera
        return CameraConfig(
            id = e.id,
            displayName = e.displayName,
            enabled = e.enabled,
            host = e.host,
            onvifPort = e.onvifPort,
            username = e.username,
            hasStoredPassword = row.hasStoredPassword,
            requiresPasswordReentry = e.requiresPasswordReentry,
            clockOffsetMs = e.clockOffsetMs,
            mainStreamUri = e.mainStreamUri,
            subStreamUri = e.subStreamUri,
            mainProfileToken = e.mainProfileToken,
            subProfileToken = e.subProfileToken,
            ptzSupported = e.ptzSupported,
            ptzProfileToken = e.ptzProfileToken,
            ptzTimeoutSupported = e.ptzTimeoutSupported,
            ptzPanMin = e.ptzPanMin,
            ptzPanMax = e.ptzPanMax,
            ptzTiltMin = e.ptzTiltMin,
            ptzTiltMax = e.ptzTiltMax,
            onvifMotionSupported = e.onvifMotionSupported,
            tapoCameraName = e.tapoCameraName,
            tapoAliases = decodeStringList(e.tapoAliasesJson),
            tapoKeywords = decodeStringList(e.tapoKeywordsJson),
            tapoNegativeKeywords = decodeStringList(e.tapoNegativeKeywordsJson),
            sortOrder = e.sortOrder
        )
    }

    fun toEntity(
        camera: CameraConfig,
        requiresPasswordReentryOverride: Boolean = camera.requiresPasswordReentry
    ): CameraEntity = CameraEntity(
        id = camera.id,
        displayName = camera.displayName,
        enabled = camera.enabled,
        host = camera.host,
        onvifPort = camera.onvifPort,
        username = camera.username,
        requiresPasswordReentry = requiresPasswordReentryOverride,
        clockOffsetMs = camera.clockOffsetMs,
        mainStreamUri = camera.mainStreamUri,
        subStreamUri = camera.subStreamUri,
        mainProfileToken = camera.mainProfileToken,
        subProfileToken = camera.subProfileToken,
        ptzSupported = camera.ptzSupported,
        ptzProfileToken = camera.ptzProfileToken,
        ptzTimeoutSupported = camera.ptzTimeoutSupported,
        ptzPanMin = camera.ptzPanMin,
        ptzPanMax = camera.ptzPanMax,
        ptzTiltMin = camera.ptzTiltMin,
        ptzTiltMax = camera.ptzTiltMax,
        onvifMotionSupported = camera.onvifMotionSupported,
        tapoCameraName = camera.tapoCameraName,
        tapoAliasesJson = encodeStringList(camera.tapoAliases),
        tapoKeywordsJson = encodeStringList(camera.tapoKeywords),
        tapoNegativeKeywordsJson = encodeStringList(camera.tapoNegativeKeywords),
        sortOrder = camera.sortOrder
    )

    fun toDomain(e: CameraScheduleEntity): CameraSchedule = CameraSchedule(
        id = e.id,
        cameraId = e.cameraId,
        name = e.name,
        enabled = e.enabled,
        activeDays = decodeActiveDaysMask(e.activeDaysMask),
        startTime = minuteOfDayToLocalTime(e.startMinuteOfDay),
        endTime = minuteOfDayToLocalTime(e.endMinuteOfDay),
        isAllDay = e.isAllDay,
        triggers = decodeTriggersMask(e.triggersMask)
    )

    fun toEntity(schedule: CameraSchedule): CameraScheduleEntity = CameraScheduleEntity(
        id = schedule.id,
        cameraId = schedule.cameraId,
        name = schedule.name,
        enabled = schedule.enabled,
        activeDaysMask = encodeActiveDaysMask(schedule.activeDays),
        startMinuteOfDay = localTimeToMinuteOfDay(schedule.startTime),
        endMinuteOfDay = localTimeToMinuteOfDay(schedule.endTime),
        isAllDay = schedule.isAllDay,
        triggersMask = encodeTriggersMask(schedule.triggers)
    )

    fun toDomain(e: AlertLogEntity): AlertLogEntry = AlertLogEntry(
        id = e.id,
        timestampMs = e.timestampMs,
        triggerType = TriggerType.valueOf(e.triggerType),
        cameraId = e.cameraId,
        cameraNameSnapshot = e.cameraNameSnapshot,
        scheduleId = e.scheduleId,
        outcome = AlertOutcome.valueOf(e.outcome),
        reasonDetail = e.reasonDetail,
        rawTitle = e.rawTitle,
        rawText = e.rawText,
        rawBigText = e.rawBigText,
        rawSubText = e.rawSubText,
        rawTextLinesJson = e.rawTextLinesJson
    )

    fun toCappedEntity(entry: AlertLogEntry): AlertLogEntity = AlertLogEntity(
        id = entry.id,
        timestampMs = entry.timestampMs,
        triggerType = entry.triggerType.name,
        cameraId = entry.cameraId,
        cameraNameSnapshot = entry.cameraNameSnapshot,
        scheduleId = entry.scheduleId,
        outcome = entry.outcome.name,
        reasonDetail = entry.reasonDetail,
        rawTitle = entry.rawTitle?.take(MAX_RAW_FIELD_CHARS),
        rawText = entry.rawText?.take(MAX_RAW_FIELD_CHARS),
        rawBigText = entry.rawBigText?.take(MAX_RAW_FIELD_CHARS),
        rawSubText = entry.rawSubText?.take(MAX_RAW_FIELD_CHARS),
        rawTextLinesJson = capRawTextLinesJson(entry.rawTextLinesJson)
    )

    fun encodeActiveDaysMask(days: Set<DayOfWeek>): Int =
        days.fold(0) { mask, day -> mask or (1 shl (day.value - 1)) }

    fun decodeActiveDaysMask(mask: Int): Set<DayOfWeek> =
        DayOfWeek.entries.filterTo(linkedSetOf()) { day ->
            (mask and (1 shl (day.value - 1))) != 0
        }

    fun encodeTriggersMask(triggers: Set<TriggerType>): Int =
        triggers.fold(0) { mask, trigger ->
            mask or when (trigger) {
                TriggerType.TAPO_BABY_CRY -> BIT_TAPO_BABY_CRY
                TriggerType.ONVIF_MOTION -> BIT_ONVIF_MOTION
            }
        }

    fun decodeTriggersMask(mask: Int): Set<TriggerType> = buildSet {
        if ((mask and BIT_TAPO_BABY_CRY) != 0) add(TriggerType.TAPO_BABY_CRY)
        if ((mask and BIT_ONVIF_MOTION) != 0) add(TriggerType.ONVIF_MOTION)
    }

    fun localTimeToMinuteOfDay(time: LocalTime): Int = time.hour * 60 + time.minute

    fun minuteOfDayToLocalTime(minuteOfDay: Int): LocalTime {
        val clamped = minuteOfDay.coerceIn(0, 1439)
        return LocalTime.of(clamped / 60, clamped % 60)
    }

    private fun encodeStringList(values: List<String>): String =
        json.encodeToString(values)

    private fun decodeStringList(rawJson: String): List<String> =
        runCatching { json.decodeFromString<List<String>>(rawJson) }.getOrDefault(emptyList())

    internal fun capRawTextLinesJson(rawJson: String?): String? {
        if (rawJson == null) return null
        val decoded = runCatching { json.decodeFromString<List<String>>(rawJson) }
        val lines = decoded.getOrElse {
            listOf(rawJson)
        }
        val capped = lines
            .take(MAX_RAW_TEXT_LINES)
            .map { it.take(MAX_RAW_FIELD_CHARS) }
        return json.encodeToString(capped)
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.TriggerType
import com.babycam.ui.screens.computeSplitColumns
import com.babycam.ui.viewmodels.AlertLogViewModel
import com.babycam.ui.viewmodels.CoverageMode
import com.babycam.ui.viewmodels.CoverageSegment
import com.babycam.ui.viewmodels.SchedulesViewModel
import com.babycam.ui.viewmodels.SetupChecklistViewModel
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NavigationSyncTest {

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun navKeys_haveSerializableDescriptorsAndValueEquality() {
        val serializer: KSerializer<BabyCamRoute> = BabyCamRoute.serializer()
        assertEquals("com.babycam.ui.navigation.BabyCamRoute", serializer.descriptor.serialName)
        assertEquals(7, serializer.descriptor.getElementDescriptor(1).elementsCount)

        assertEquals(BabyCamRoute.AddEditCamera("cam_1"), BabyCamRoute.AddEditCamera("cam_1"))
        assertNotEquals(BabyCamRoute.AddEditCamera("cam_1"), BabyCamRoute.AddEditCamera(null))
        assertEquals(BabyCamRoute.Schedules("cam_2"), BabyCamRoute.Schedules("cam_2"))
    }

    @Test
    fun resetBackStackToLiveMonitor_clearsNestedSettingsRoutes() {
        val backStack = NavBackStack<NavKey>(
            BabyCamRoute.LiveMonitor,
            BabyCamRoute.GlobalSettings,
            BabyCamRoute.CameraList,
            BabyCamRoute.AddEditCamera("cam_1")
        )
        resetBackStackToLiveMonitor(backStack)
        assertEquals(listOf<NavKey>(BabyCamRoute.LiveMonitor), backStack.toList())
    }

    @Test
    fun computeSplitColumns_matchesAdaptiveGridSpec() {
        assertEquals(1, computeSplitColumns(1, isLandscape = false))
        assertEquals(1, computeSplitColumns(2, isLandscape = false))
        assertEquals(2, computeSplitColumns(2, isLandscape = true))
        assertEquals(2, computeSplitColumns(3, isLandscape = false))
        assertEquals(2, computeSplitColumns(4, isLandscape = true))
        assertEquals(2, computeSplitColumns(5, isLandscape = false))
        assertEquals(3, computeSplitColumns(6, isLandscape = true))
        assertEquals(2, computeSplitColumns(7, isLandscape = false))
        assertEquals(3, computeSplitColumns(8, isLandscape = true))
    }

    @Test
    fun buildWeeklyCoverage_combinesOverlappingCryAndMotionIntoBoth() {
        val crySched = CameraSchedule(
            id = "s_cry",
            cameraId = "cam_1",
            name = "Nap",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(13, 0),
            endTime = LocalTime.of(15, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        val motionSched = CameraSchedule(
            id = "s_motion",
            cameraId = "cam_1",
            name = "Motion",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startTime = LocalTime.of(14, 0),
            endTime = LocalTime.of(16, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.ONVIF_MOTION)
        )

        val rows = SchedulesViewModel.buildWeeklyCoverage(listOf(crySched, motionSched))
        val mon = rows.first { it.dayOfWeek == DayOfWeek.MONDAY }
        assertEquals(
            listOf(
                CoverageSegment(13 * 60, 14 * 60, CoverageMode.CRY, "s_cry"),
                CoverageSegment(14 * 60, 15 * 60, CoverageMode.BOTH, "s_cry"),
                CoverageSegment(15 * 60, 16 * 60, CoverageMode.MOTION, "s_motion")
            ),
            mon.segments
        )
    }

    @Test
    fun formatTimeoutAndAlertLogHelpers_produceExpectedPlainEnglish() {
        assertEquals("30 seconds", SetupChecklistViewModel.formatTimeoutMillis(30_000L))
        assertEquals("1 minute", SetupChecklistViewModel.formatTimeoutMillis(60_000L))
        assertEquals("5 minutes", SetupChecklistViewModel.formatTimeoutMillis(300_000L))

        val entry = AlertLogEntry(
            id = 1L,
            timestampMs = 1_000L,
            triggerType = TriggerType.TAPO_BABY_CRY,
            cameraId = null,
            cameraNameSnapshot = null,
            scheduleId = null,
            outcome = AlertOutcome.SUPPRESSED_SETTINGS_GUARD,
            reasonDetail = "Suppressed",
            rawTitle = "Nursery",
            rawText = "Baby crying",
            rawBigText = null,
            rawSubText = "Tapo",
            rawTextLinesJson = "[\"Line A\",\"Line B\"]"
        )
        val chips = AlertLogViewModel.extractNotificationChips(entry)
        assertEquals(5, chips.size)
        assertTrue(chips.any { it.sourceLabel == "Title" && it.value == "Nursery" })
        assertTrue(chips.any { it.sourceLabel == "Line 2" && it.value == "Line B" })
        assertEquals("Paused (editing)", AlertLogViewModel.plainEnglishOutcome(entry.outcome))
    }
}

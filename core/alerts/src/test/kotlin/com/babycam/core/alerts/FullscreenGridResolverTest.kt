/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.alerts

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.TriggerType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FullscreenGridResolverTest {

    private fun cam(id: String, name: String = id) = CameraConfig(
        id = id,
        displayName = name,
        enabled = true,
        host = "192.168.1.50",
        username = "admin",
        hasStoredPassword = true,
        mainStreamUri = "rtsp://192.168.1.50:554/stream1",
        subStreamUri = "rtsp://192.168.1.50:554/stream2"
    )

    @Test
    fun `resolves presets and portrait vs landscape edge clearance flags`() {
        val cams = listOf(cam("c1"), cam("c2"), cam("c3"), cam("c4"))

        // 2-Up Portrait vs Landscape
        val splitCfg = FullscreenGridConfig(
            preset = GridLayoutPreset.SPLIT_2,
            slots = listOf(GridSlotConfig(0, "c1"), GridSlotConfig(1, "c2"))
        )
        val splitPortrait = FullscreenGridResolver.resolve(splitCfg, cams, isLandscape = false)
        assertEquals(GridLayoutPreset.SPLIT_2, splitPortrait.effectivePreset)
        assertEquals(listOf("c1", "c2"), splitPortrait.effectiveCameraIds)
        assertTrue(splitPortrait.slots[0].isTopRow && !splitPortrait.slots[0].isBottomRow)
        assertTrue(!splitPortrait.slots[1].isTopRow && splitPortrait.slots[1].isBottomRow)

        val splitLandscape = FullscreenGridResolver.resolve(splitCfg, cams, isLandscape = true)
        assertTrue(splitLandscape.slots[0].isTopRow && splitLandscape.slots[0].isBottomRow)
        assertTrue(splitLandscape.slots[1].isTopRow && splitLandscape.slots[1].isBottomRow)

        // 3-Up Focus Portrait vs Landscape
        val focusCfg = FullscreenGridConfig(
            preset = GridLayoutPreset.GRID_3_FOCUS,
            slots = listOf(GridSlotConfig(0, "c1"), GridSlotConfig(1, "c2"), GridSlotConfig(2, "c3"))
        )
        val focusPortrait = FullscreenGridResolver.resolve(focusCfg, cams, isLandscape = false)
        assertTrue(focusPortrait.slots[0].isTopRow && !focusPortrait.slots[0].isBottomRow)
        assertTrue(!focusPortrait.slots[1].isTopRow && focusPortrait.slots[1].isBottomRow)
        assertTrue(!focusPortrait.slots[2].isTopRow && focusPortrait.slots[2].isBottomRow)

        val focusLandscape = FullscreenGridResolver.resolve(focusCfg, cams, isLandscape = true)
        assertTrue(focusLandscape.slots[0].isTopRow && focusLandscape.slots[0].isBottomRow)
        assertTrue(focusLandscape.slots[1].isTopRow && !focusLandscape.slots[1].isBottomRow)
        assertTrue(!focusLandscape.slots[2].isTopRow && focusLandscape.slots[2].isBottomRow)
    }

    @Test
    fun `falls back automatically to AUTO when all configured cameras disappear`() {
        val cams = listOf(cam("c1"), cam("c2"))
        val staleCfg = FullscreenGridConfig(
            preset = GridLayoutPreset.SPLIT_2,
            slots = listOf(GridSlotConfig(0, "deleted-1"), GridSlotConfig(1, "deleted-2"))
        )
        val plan = FullscreenGridResolver.resolve(staleCfg, cams)
        assertTrue(plan.usedFallback)
        assertEquals(listOf("c1", "c2"), plan.effectiveCameraIds)
    }

    @Test
    fun `unassigned alert promotion follows 3-step empty-expand-evict priority and protects recordings`() {
        val cams = listOf(cam("c1"), cam("c2"), cam("c3"), cam("c4"), cam("c5"))

        // Step 1: Fill empty slot in 2x2
        val withEmpty = FullscreenGridConfig(
            preset = GridLayoutPreset.GRID_2X2,
            slots = listOf(
                GridSlotConfig(0, "c1"),
                GridSlotConfig(1, "c2"),
                GridSlotConfig(2, null),
                GridSlotConfig(3, "c4")
            )
        )
        val step1 = FullscreenGridResolver.resolve(
            config = withEmpty,
            enabledCameras = cams,
            promotedAlertCameraIds = listOf("c3")
        )
        assertEquals("c3", step1.slots[2].camera?.id)
        assertTrue(step1.slots[2].isPromotedAlert)
        assertFalse(step1.slots[0].isPromotedAlert)

        // Step 2: Expand 2-Up to 3-Up Focus
        val split2 = FullscreenGridConfig(
            preset = GridLayoutPreset.SPLIT_2,
            slots = listOf(GridSlotConfig(0, "c1"), GridSlotConfig(1, "c2"))
        )
        val step2 = FullscreenGridResolver.resolve(
            config = split2,
            enabledCameras = cams,
            promotedAlertCameraIds = listOf("c3")
        )
        assertEquals(GridLayoutPreset.GRID_3_FOCUS, step2.effectivePreset)
        assertEquals(listOf("c1", "c2", "c3"), step2.effectiveCameraIds)
        assertTrue(step2.slots[2].isPromotedAlert)

        // Step 3: At 4 occupied slots, evict lowest-priority slot (3 -> 0) skipping recordings & active audio
        val full2x2 = FullscreenGridConfig(
            preset = GridLayoutPreset.GRID_2X2,
            slots = listOf(
                GridSlotConfig(0, "c1"),
                GridSlotConfig(1, "c2"),
                GridSlotConfig(2, "c3"),
                GridSlotConfig(3, "c4")
            )
        )
        val step3 = FullscreenGridResolver.resolve(
            config = full2x2,
            enabledCameras = cams,
            promotedAlertCameraIds = listOf("c5"),
            alertBadges = mapOf("c5" to AlertBadgeInfo("c5", TriggerType.TAPO_BABY_CRY, 1_000L)),
            recordingCameraIds = setOf("c4"),
            activeAudioCameraId = "c3"
        )
        // c4 is recording, c3 has active audio -> c2 (slot index 1) is evicted!
        assertEquals(listOf("c1", "c5", "c3", "c4"), step3.effectiveCameraIds)
        assertTrue(step3.slots[1].isPromotedAlert)

        // If all 4 slots are recording, never evict any recording
        val allRecording = FullscreenGridResolver.resolve(
            config = full2x2,
            enabledCameras = cams,
            promotedAlertCameraIds = listOf("c5"),
            recordingCameraIds = setOf("c1", "c2", "c3", "c4")
        )
        assertEquals(listOf("c1", "c2", "c3", "c4"), allRecording.effectiveCameraIds)
        assertNull(allRecording.slots.firstOrNull { it.camera?.id == "c5" })
    }
}

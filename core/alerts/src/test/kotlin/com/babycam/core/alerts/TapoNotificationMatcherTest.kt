/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.alerts

import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.RawTapoNotification
import com.babycam.core.model.TriggerType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TapoNotificationMatcherTest {

    private fun cam(
        id: String,
        tapoName: String,
        aliases: List<String> = emptyList(),
        enabled: Boolean = true,
        sortOrder: Int = 0
    ) = CameraConfig(
        id = id,
        displayName = tapoName,
        enabled = enabled,
        host = "192.168.1.50",
        username = "admin",
        hasStoredPassword = true,
        mainStreamUri = "rtsp://192.168.1.50:554/stream1",
        subStreamUri = "rtsp://192.168.1.50:554/stream2",
        tapoCameraName = tapoName,
        tapoAliases = aliases,
        sortOrder = sortOrder
    )

    private fun raw(
        key: String = "0|com.tplink.iot|1|null|100",
        postTimeMs: Long = 100_000L,
        title: String? = null,
        text: String? = null,
        bigText: String? = null,
        subText: String? = null,
        textLines: List<String> = emptyList()
    ) = RawTapoNotification(
        key = key,
        packageName = "com.tplink.iot",
        postTimeMs = postTimeMs,
        title = title,
        text = text,
        bigText = bigText,
        subText = subText,
        textLines = textLines
    )

    @Test
    fun `matches InboxStyle multi-camera bundle returning all matched cameras`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")
        val bedroom = cam("cam-2", "Bedroom")
        val notif = raw(
            title = "Tapo",
            textLines = listOf(
                "Nursery: Baby Crying detected",
                "Bedroom: Cry detected just now"
            )
        )

        val result = matcher.evaluate(notif, listOf(nursery, bedroom), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(result is TapoMatchResult.Matched)
        val matched = result as TapoMatchResult.Matched
        assertEquals(listOf("cam-1", "cam-2"), matched.matches.map { it.camera.id })
        assertEquals(2, matched.newLinesProcessed.size)
    }

    @Test
    fun `InboxStyle seen lines per sbn key prevents retrigger when unrelated line appended`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")
        val living = cam("cam-2", "Living Room")
        val key = "0|com.tplink.iot|42|null|1000"

        val first = raw(
            key = key,
            postTimeMs = 100_000L,
            title = "Tapo",
            textLines = listOf("Nursery: Baby Crying detected")
        )
        val res1 = matcher.evaluate(first, listOf(nursery, living), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(res1 is TapoMatchResult.Matched)

        val updated = raw(
            key = key,
            postTimeMs = 115_000L,
            title = "Tapo",
            textLines = listOf(
                "Nursery: Baby Crying detected",
                "Living Room: Motion detected"
            )
        )
        val res2 = matcher.evaluate(updated, listOf(nursery, living), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(res2 is TapoMatchResult.Unmatched)

        // Removing notification clears seen lines so same text can match again later
        matcher.onNotificationRemoved(key)
        val repostAfterDismiss = raw(
            key = key,
            postTimeMs = 120_000L,
            title = "Tapo",
            textLines = listOf("Nursery: Baby Crying detected")
        )
        val res3 = matcher.evaluate(repostAfterDismiss, listOf(nursery, living), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(res3 is TapoMatchResult.Matched)
    }

    @Test
    fun `InboxStyle cross-line isolation never joins camera on line A with keyword on line B`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")

        val notif = raw(
            title = "Tapo",
            textLines = listOf(
                "Nursery",
                "Baby Crying detected"
            )
        )
        val result = matcher.evaluate(notif, listOf(nursery), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(result is TapoMatchResult.Unmatched)
    }

    @Test
    fun `InboxStyle pairs title and subText when title has no keyword and line has no camera name`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")

        val paired = raw(
            key = "k1",
            title = "Nursery",
            textLines = listOf("Baby crying detected")
        )
        val res1 = matcher.evaluate(paired, listOf(nursery), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(res1 is TapoMatchResult.Matched)
        assertEquals("cam-1", (res1 as TapoMatchResult.Matched).matches.single().camera.id)

        // If title contains a keyword, do NOT pair title with camera-only line
        val titleHasKeyword = raw(
            key = "k2",
            title = "Baby crying",
            textLines = listOf("Nursery: Motion detected")
        )
        val res2 = matcher.evaluate(titleHasKeyword, listOf(nursery), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(res2 is TapoMatchResult.Unmatched)
    }

    @Test
    fun `strips invisible Cf characters and applies NFKC normalization`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")

        val notif = raw(
            title = "Ｎｕｒｓｅｒｙ\u200B",
            text = "Ｂａｂｙ\u00AD  Ｃｒｙｉｎｇ   detected"
        )
        val result = matcher.evaluate(notif, listOf(nursery), listenerConnectedWallTimeMs = 90_000L)
        assertTrue(result is TapoMatchResult.Matched)
        assertEquals("cam-1", (result as TapoMatchResult.Matched).matches.single().camera.id)
    }

    @Test
    fun `escapes regex metacharacters and matches longest camera name first`() {
        val matcher = TapoNotificationMatcher()
        val babyCam = cam("cam-short", "Baby", sortOrder = 0)
        val babyRoomCam = cam("cam-long", "Baby Room", sortOrder = 1)
        val parensCam = cam("cam-parens", "Baby (Left)", aliases = listOf("Cam #1"))

        // "Baby Room: Baby Crying" contains "Baby" as a standalone word inside "Baby Crying" — longest-match-first must select "Baby Room"
        val resLong = matcher.evaluate(
            raw(key = "k-long", title = "Baby Room", text = "Baby Crying"),
            listOf(babyCam, babyRoomCam),
            listenerConnectedWallTimeMs = 90_000L
        )
        assertTrue(resLong is TapoMatchResult.Matched)
        assertEquals("cam-long", (resLong as TapoMatchResult.Matched).matches.single().camera.id)

        // Regex metacharacters in camera name and alias
        val resParens = matcher.evaluate(
            raw(key = "k-parens", title = "Baby (Left)", text = "Cry detected"),
            listOf(parensCam),
            listenerConnectedWallTimeMs = 90_000L
        )
        assertTrue(resParens is TapoMatchResult.Matched)

        val resHash = matcher.evaluate(
            raw(key = "k-hash", title = "Cam #1", text = "Cry detected"),
            listOf(parensCam),
            listenerConnectedWallTimeMs = 90_000L
        )
        assertTrue(resHash is TapoMatchResult.Matched)
    }

    @Test
    fun `negative keywords suppress matching`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")

        for (phrase in listOf("not crying", "stopped crying", "crying detection enabled")) {
            val res = matcher.evaluate(
                raw(key = "neg-$phrase", title = "Nursery", text = "Baby $phrase"),
                listOf(nursery),
                listenerConnectedWallTimeMs = 90_000L
            )
            assertTrue(res is TapoMatchResult.Unmatched, "Expected unmatched for '$phrase'")
        }
    }

    @Test
    fun `discards stale pre-rebind notifications and deduplicates exact reposts`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")

        // Stale: 94_999 < 100_000 - 5_000
        val stale = raw(postTimeMs = 94_999L, title = "Nursery", text = "Baby crying")
        assertEquals(
            TapoMatchResult.StaleIgnored,
            matcher.evaluate(stale, listOf(nursery), listenerConnectedWallTimeMs = 100_000L)
        )

        // Within 5s rebind grace: 95_000 >= 100_000 - 5_000
        val valid = raw(postTimeMs = 95_000L, title = "Nursery", text = "Baby crying")
        assertTrue(
            matcher.evaluate(valid, listOf(nursery), listenerConnectedWallTimeMs = 100_000L) is TapoMatchResult.Matched
        )

        // Exact repost ignored
        assertEquals(
            TapoMatchResult.DuplicateIgnored,
            matcher.evaluate(valid, listOf(nursery), listenerConnectedWallTimeMs = 100_000L)
        )
    }

    @Test
    fun `previewHistoricalMatch warns on generic text matching non-cry logs`() {
        val matcher = TapoNotificationMatcher()
        val logs = listOf(
            AlertLogEntry(
                id = 1,
                timestampMs = 1_000L,
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = "cam-1",
                cameraNameSnapshot = "Nursery",
                scheduleId = "s1",
                outcome = AlertOutcome.WOKE_SCREEN,
                reasonDetail = "Matched",
                rawTitle = "Tapo",
                rawText = "Nursery: Baby crying detected",
                rawBigText = null,
                rawSubText = null,
                rawTextLinesJson = null
            ),
            AlertLogEntry(
                id = 2,
                timestampMs = 2_000L,
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = null,
                cameraNameSnapshot = null,
                scheduleId = null,
                outcome = AlertOutcome.UNMATCHED_TAPO_NOTIFICATION,
                reasonDetail = "Unmatched",
                rawTitle = "Tapo",
                rawText = "Living Room: Person detected",
                rawBigText = null,
                rawSubText = null,
                rawTextLinesJson = null
            )
        )

        val genericPreview = matcher.previewHistoricalMatch("detected", logs)
        assertEquals(2, genericPreview.matchCount)
        assertNotNull(genericPreview.warning)

        val specificPreview = matcher.previewHistoricalMatch("Baby crying", logs)
        assertEquals(1, specificPreview.matchCount)
        assertNull(specificPreview.warning)
    }

    @Test
    fun `bounds unmatched raw fields to 512 chars and 10 lines and evicts LRU caches past capacity`() {
        val matcher = TapoNotificationMatcher()
        val nursery = cam("cam-1", "Nursery")

        // Verify bounding on unmatched
        val longTitle = "X".repeat(700)
        val manyLines = (1..15).map { "Unrelated line $it: " + "Y".repeat(600) }
        val unmatched = matcher.evaluate(
            raw(key = "bound-key", title = longTitle, textLines = manyLines),
            listOf(nursery),
            listenerConnectedWallTimeMs = 90_000L
        )
        assertTrue(unmatched is TapoMatchResult.Unmatched)
        val bounded = (unmatched as TapoMatchResult.Unmatched).boundedRaw
        assertEquals(512, bounded.title?.length)
        assertEquals(10, bounded.textLines.size)
        assertTrue(bounded.textLines.all { it.length == 512 })

        // Verify repost LRU cache capacity = 64
        val firstNotif = raw(key = "repost-0", postTimeMs = 100_000L, title = "Nursery", text = "Baby crying")
        assertTrue(matcher.evaluate(firstNotif, listOf(nursery), 90_000L) is TapoMatchResult.Matched)
        for (i in 1..64) {
            val n = raw(key = "repost-$i", postTimeMs = 100_000L + i, title = "Nursery", text = "Baby crying")
            assertTrue(matcher.evaluate(n, listOf(nursery), 90_000L) is TapoMatchResult.Matched)
        }
        // repost-0 was evicted after 64 newer entries, so it matches again instead of DuplicateIgnored
        assertTrue(matcher.evaluate(firstNotif, listOf(nursery), 90_000L) is TapoMatchResult.Matched)

        // Verify seen-lines LRU key map capacity = 128
        val seen0 = raw(key = "seen-0", postTimeMs = 200_000L, title = "Tapo", textLines = listOf("Nursery: Baby crying"))
        assertTrue(matcher.evaluate(seen0, listOf(nursery), 90_000L) is TapoMatchResult.Matched)
        for (i in 1..128) {
            val n = raw(key = "seen-$i", postTimeMs = 200_000L + i, title = "Tapo", textLines = listOf("Nursery: Baby crying"))
            assertTrue(matcher.evaluate(n, listOf(nursery), 90_000L) is TapoMatchResult.Matched)
        }
        // seen-0 key was evicted; posting with different postTimeMs sees line as fresh
        val seen0Later = seen0.copy(postTimeMs = 300_000L)
        assertTrue(matcher.evaluate(seen0Later, listOf(nursery), 90_000L) is TapoMatchResult.Matched)
    }
}

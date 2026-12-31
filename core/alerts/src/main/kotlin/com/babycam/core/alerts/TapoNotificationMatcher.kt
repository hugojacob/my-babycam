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
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

data class MatchedCamera(
    val camera: CameraConfig,
    val matchedRuleDetail: String
)

data class HistoricalMatchPreview(
    val matchCount: Int,
    val warning: String?
)

sealed interface TapoMatchResult {
    data class Matched(
        val matches: List<MatchedCamera>,
        val newLinesProcessed: List<String>
    ) : TapoMatchResult

    data object DuplicateIgnored : TapoMatchResult

    data object StaleIgnored : TapoMatchResult

    data class Unmatched(
        val reason: String,
        val boundedRaw: RawTapoNotification
    ) : TapoMatchResult
}

class TapoNotificationMatcher {

    private val lock = Any()

    private val repostCache = object : LinkedHashMap<String, Boolean>(REPOST_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > REPOST_CACHE_CAPACITY
    }

    private val seenLinesByKey = object : LinkedHashMap<String, MutableSet<String>>(SEEN_KEYS_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<String>>?): Boolean =
            size > SEEN_KEYS_CAPACITY
    }

    fun onNotificationRemoved(key: String) {
        synchronized(lock) {
            seenLinesByKey.remove(key)
        }
    }

    fun evaluate(
        raw: RawTapoNotification,
        cameras: List<CameraConfig>,
        listenerConnectedWallTimeMs: Long
    ): TapoMatchResult {
        if (raw.postTimeMs < listenerConnectedWallTimeMs - STALE_REBIND_GRACE_MS) {
            return TapoMatchResult.StaleIgnored
        }

        val boundedRaw = boundRaw(raw)

        val normTitle = normalizeText(raw.title)
        val normText = normalizeText(raw.text)
        val normBigText = normalizeText(raw.bigText)
        val normSubText = normalizeText(raw.subText)
        val normTextLines = raw.textLines
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() }

        val normalizedSignature = buildString {
            append(normTitle).append('\u0000')
            append(normText).append('\u0000')
            append(normBigText).append('\u0000')
            append(normSubText).append('\u0000')
            normTextLines.forEach { line ->
                append(line).append('\u0001')
            }
        }
        val repostKey = "${raw.key}|${raw.postTimeMs}|${sha256Hex(normalizedSignature)}"

        val newLines: List<String>
        synchronized(lock) {
            if (repostCache.containsKey(repostKey)) {
                return TapoMatchResult.DuplicateIgnored
            }
            repostCache[repostKey] = true

            newLines = if (normTextLines.isNotEmpty()) {
                val seenForKey = seenLinesByKey.getOrPut(raw.key) { LinkedHashSet() }
                normTextLines.filter { line -> seenForKey.add(line) }
            } else {
                emptyList()
            }
        }

        if (normTextLines.isNotEmpty()) {
            if (newLines.isEmpty()) {
                return TapoMatchResult.Unmatched(
                    reason = "All InboxStyle lines already seen for key",
                    boundedRaw = boundedRaw
                )
            }
            return evaluateInboxLines(
                newLines = newLines,
                normTitle = normTitle,
                normSubText = normSubText,
                cameras = cameras,
                boundedRaw = boundedRaw
            )
        }

        val flatCorpus = listOf(normTitle, normText, normBigText, normSubText)
            .filter { it.isNotEmpty() }
            .joinToString(" ")

        if (flatCorpus.isEmpty()) {
            return TapoMatchResult.Unmatched(
                reason = "Notification contains no matchable text",
                boundedRaw = boundedRaw
            )
        }

        val candidates = buildSortedCandidates(cameras)
        val outcome = evaluateSegment(flatCorpus, candidates)
        return when (outcome) {
            is SegmentMatch.Success -> TapoMatchResult.Matched(
                matches = listOf(outcome.matched),
                newLinesProcessed = listOf(flatCorpus)
            )
            is SegmentMatch.Failure -> TapoMatchResult.Unmatched(
                reason = outcome.reason,
                boundedRaw = boundedRaw
            )
        }
    }

    fun previewHistoricalMatch(
        candidateText: String,
        recentLogs: List<AlertLogEntry>
    ): HistoricalMatchPreview {
        val normCandidate = normalizeText(candidateText)
        if (normCandidate.isEmpty()) {
            return HistoricalMatchPreview(matchCount = 0, warning = null)
        }

        var matchCount = 0
        var nonCryMatchCount = 0

        for (entry in recentLogs) {
            val joinedRaw = listOfNotNull(
                entry.rawTitle,
                entry.rawText,
                entry.rawBigText,
                entry.rawSubText,
                entry.rawTextLinesJson
            ).joinToString(" ")
                .ifBlank { entry.reasonDetail }

            val normLogText = normalizeText(joinedRaw)
            if (normLogText.contains(normCandidate)) {
                matchCount++
                val isNonCry = when {
                    entry.triggerType == TriggerType.ONVIF_MOTION -> true
                    entry.outcome == AlertOutcome.UNMATCHED_TAPO_NOTIFICATION -> {
                        // Treat unmatched Tapo logs without cry wording as non-cry notifications (e.g., motion/person)
                        !containsCryTerms(normLogText)
                    }
                    else -> false
                }
                if (isNonCry) {
                    nonCryMatchCount++
                }
            }
        }

        val warning = when {
            nonCryMatchCount > 0 ->
                "Too generic: \"$candidateText\" matches $nonCryMatchCount non-cry log entry/entries in recent history."
            matchCount > 0 && normCandidate.length < 3 ->
                "Short keyword \"$candidateText\" may match unrelated notifications."
            else -> null
        }

        return HistoricalMatchPreview(matchCount = matchCount, warning = warning)
    }

    private fun evaluateInboxLines(
        newLines: List<String>,
        normTitle: String,
        normSubText: String,
        cameras: List<CameraConfig>,
        boundedRaw: RawTapoNotification
    ): TapoMatchResult {
        val candidates = buildSortedCandidates(cameras)
        val allPositiveKeywords = cameras
            .flatMap { it.tapoKeywords }
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() }
            .distinct()

        val titleHasKeyword = normTitle.isNotEmpty() &&
            allPositiveKeywords.any { kw -> normTitle.contains(kw) }

        val matchesByCameraId = LinkedHashMap<String, MatchedCamera>()
        var lastFailureReason = "No camera or cry keyword matched in new InboxStyle lines"

        for (line in newLines) {
            val lineHasAnyCamera = candidates.any { it.wordBoundaryRegex.containsMatchIn(line) }
            val directOutcome = evaluateSegment(line, candidates)
            when (directOutcome) {
                is SegmentMatch.Success -> {
                    matchesByCameraId.putIfAbsent(directOutcome.matched.camera.id, directOutcome.matched)
                }
                is SegmentMatch.Failure -> {
                    lastFailureReason = directOutcome.reason
                    // Pair title/subText ONLY when title has no keyword AND the line has no camera name
                    if (!lineHasAnyCamera && !titleHasKeyword && (normTitle.isNotEmpty() || normSubText.isNotEmpty())) {
                        val contextual = listOf(normTitle, normSubText, line)
                            .filter { it.isNotEmpty() }
                            .joinToString(" ")
                        val contextOutcome = evaluateSegment(contextual, candidates)
                        when (contextOutcome) {
                            is SegmentMatch.Success -> {
                                matchesByCameraId.putIfAbsent(
                                    contextOutcome.matched.camera.id,
                                    contextOutcome.matched
                                )
                            }
                            is SegmentMatch.Failure -> {
                                lastFailureReason = contextOutcome.reason
                            }
                        }
                    }
                }
            }
        }

        return if (matchesByCameraId.isNotEmpty()) {
            TapoMatchResult.Matched(
                matches = matchesByCameraId.values.toList(),
                newLinesProcessed = newLines
            )
        } else {
            TapoMatchResult.Unmatched(
                reason = lastFailureReason,
                boundedRaw = boundedRaw
            )
        }
    }

    private fun evaluateSegment(
        segment: String,
        candidates: List<CameraNameCandidate>
    ): SegmentMatch {
        val matchedCandidate = candidates.firstOrNull { candidate ->
            candidate.wordBoundaryRegex.containsMatchIn(segment)
        } ?: return SegmentMatch.Failure("No camera name or alias matched")

        val camera = matchedCandidate.camera
        val negativeKeywords = camera.tapoNegativeKeywords
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() }

        val hitNegative = negativeKeywords.firstOrNull { neg -> segment.contains(neg) }
        if (hitNegative != null) {
            return SegmentMatch.Failure("Suppressed by negative keyword '$hitNegative'")
        }

        val positiveKeywords = camera.tapoKeywords
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() }

        val hitPositive = positiveKeywords.firstOrNull { pos -> segment.contains(pos) }
            ?: return SegmentMatch.Failure("Matched camera '${camera.displayName}' without cry keyword")

        return SegmentMatch.Success(
            MatchedCamera(
                camera = camera,
                matchedRuleDetail = "Matched '${matchedCandidate.normalizedName}' + '$hitPositive'"
            )
        )
    }

    private fun buildSortedCandidates(cameras: List<CameraConfig>): List<CameraNameCandidate> {
        val list = ArrayList<CameraNameCandidate>()
        for (camera in cameras) {
            val rawNames = buildList {
                if (camera.tapoCameraName.isNotBlank()) {
                    add(camera.tapoCameraName)
                } else if (camera.displayName.isNotBlank()) {
                    add(camera.displayName)
                }
                addAll(camera.tapoAliases)
            }
            val distinctNorm = rawNames
                .map { normalizeText(it) }
                .filter { it.isNotEmpty() }
                .distinct()

            for (normName in distinctNorm) {
                val regex = Regex(
                    pattern = "(?:^|[^\\p{L}\\p{N}])${Regex.escape(normName)}(?:$|[^\\p{L}\\p{N}])"
                )
                list.add(CameraNameCandidate(camera, normName, regex))
            }
        }
        return list.sortedWith(
            compareByDescending<CameraNameCandidate> { it.normalizedName.length }
                .thenBy { it.camera.sortOrder }
                .thenBy { it.camera.id }
        )
    }

    private fun boundRaw(raw: RawTapoNotification): RawTapoNotification =
        RawTapoNotification(
            key = raw.key,
            packageName = raw.packageName,
            postTimeMs = raw.postTimeMs,
            title = raw.title?.take(MAX_RAW_CHARS),
            text = raw.text?.take(MAX_RAW_CHARS),
            bigText = raw.bigText?.take(MAX_RAW_CHARS),
            subText = raw.subText?.take(MAX_RAW_CHARS),
            textLines = raw.textLines.take(MAX_RAW_LINES).map { it.take(MAX_RAW_CHARS) }
        )

    private fun containsCryTerms(normText: String): Boolean =
        normText.contains("baby crying") || normText.contains("cry detected")

    private data class CameraNameCandidate(
        val camera: CameraConfig,
        val normalizedName: String,
        val wordBoundaryRegex: Regex
    )

    private sealed interface SegmentMatch {
        data class Success(val matched: MatchedCamera) : SegmentMatch
        data class Failure(val reason: String) : SegmentMatch
    }

    companion object {
        private const val STALE_REBIND_GRACE_MS = 5_000L
        private const val REPOST_CACHE_CAPACITY = 64
        private const val SEEN_KEYS_CAPACITY = 128
        private const val MAX_RAW_CHARS = 512
        private const val MAX_RAW_LINES = 10

        private val invisibleFormatRegex = Regex("[\\p{Cf}]")
        private val whitespaceCollapseRegex = Regex("\\s+")

        internal fun normalizeText(input: String?): String {
            if (input.isNullOrBlank()) return ""
            val stripped = invisibleFormatRegex.replace(input, "")
            val nfkc = Normalizer.normalize(stripped, Normalizer.Form.NFKC)
            return whitespaceCollapseRegex.replace(nfkc.trim().lowercase(Locale.ROOT), " ")
        }

        private fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(StandardCharsets.UTF_8))
            return buildString(digest.size * 2) {
                for (b in digest) {
                    val v = b.toInt() and 0xFF
                    append(HEX_CHARS[v ushr 4])
                    append(HEX_CHARS[v and 0x0F])
                }
            }
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}

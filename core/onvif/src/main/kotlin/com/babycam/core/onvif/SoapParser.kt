/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import org.xmlpull.v1.XmlPullParser
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

internal object SoapParser {

    data class ParsedSoapFault(
        val code: String?,
        val subcode: String?,
        val reason: String?
    )

    data class ParsedProbeMatch(
        val endpointAddress: String?,
        val types: List<String>,
        val scopes: List<String>,
        val xAddrs: List<String>
    )

    data class ParsedServices(
        val media2Url: String? = null,
        val media1Url: String? = null,
        val ptzUrl: String? = null,
        val eventsUrl: String? = null,
        val wsPullPointSupport: Boolean? = null
    )

    data class ParsedProfile(
        val token: String,
        val width: Int,
        val height: Int,
        val bitrateLimit: Int,
        val hasPtzConfig: Boolean,
        val ptzConfigToken: String?,
        val hasDefaultPtzTimeout: Boolean,
        val videoEncoding: String? = null
    )

    data class ParsedPtzOptions(
        val panMin: Float = -1f,
        val panMax: Float = 1f,
        val tiltMin: Float = -1f,
        val tiltMax: Float = 1f,
        val ptzTimeoutSupported: Boolean = true
    )

    data class ParsedSubscription(
        val subscriptionAddress: String?,
        val currentTime: Instant?,
        val terminationTime: Instant?
    )

    data class ParsedNotificationMessage(
        val topic: String?,
        val propertyOperation: String?,
        val dataItems: Map<String, String>
    )

    data class ParsedPullMessages(
        val currentTime: Instant?,
        val terminationTime: Instant?,
        val messages: List<ParsedNotificationMessage>
    )

    fun parseSoapFault(pullParserProvider: PullParserProvider, xml: String): ParsedSoapFault? {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var inFault = false
        var faultDepth = 0
        var inCode = false
        var inSubcode = false
        var inReason = false
        var code: String? = null
        var subcode: String? = null
        var reason: String? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    if (!inFault && tag == "Fault") {
                        inFault = true
                        faultDepth = parser.depth
                    } else if (inFault) {
                        when (tag) {
                            "Code" -> inCode = true
                            "Subcode" -> inSubcode = true
                            "Reason" -> inReason = true
                            "Value" -> {
                                val text = parser.nextTextSafe().trim()
                                if (inSubcode && subcode == null) {
                                    subcode = text
                                } else if (inCode && code == null) {
                                    code = text
                                }
                            }
                            "Text" -> {
                                if (inReason && reason == null) {
                                    reason = parser.nextTextSafe().trim()
                                }
                            }
                            "faultcode" -> if (code == null) code = parser.nextTextSafe().trim()
                            "faultstring" -> if (reason == null) reason = parser.nextTextSafe().trim()
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.localTag()
                    if (inFault && tag == "Fault" && parser.depth == faultDepth) {
                        break
                    }
                    when (tag) {
                        "Code" -> inCode = false
                        "Subcode" -> inSubcode = false
                        "Reason" -> inReason = false
                    }
                }
            }
            eventType = parser.next()
        }

        return if (inFault) ParsedSoapFault(code = code, subcode = subcode, reason = reason) else null
    }

    fun parseProbeMatches(pullParserProvider: PullParserProvider, xml: String): List<ParsedProbeMatch> {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        val matches = mutableListOf<ParsedProbeMatch>()

        var inMatch = false
        var matchDepth = 0
        var inEndpointRef = false
        var endpointAddress: String? = null
        var types = emptyList<String>()
        var scopes = emptyList<String>()
        var xAddrs = emptyList<String>()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    if (!inMatch && tag == "ProbeMatch") {
                        inMatch = true
                        matchDepth = parser.depth
                        inEndpointRef = false
                        endpointAddress = null
                        types = emptyList()
                        scopes = emptyList()
                        xAddrs = emptyList()
                    } else if (inMatch) {
                        when (tag) {
                            "EndpointReference" -> inEndpointRef = true
                            "Address" -> if (inEndpointRef && endpointAddress == null) {
                                endpointAddress = parser.nextTextSafe().trim().takeIf { it.isNotEmpty() }
                            }
                            "Types" -> types = splitWhitespace(parser.nextTextSafe())
                            "Scopes" -> scopes = splitWhitespace(parser.nextTextSafe())
                            "XAddrs" -> xAddrs = splitWhitespace(parser.nextTextSafe())
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.localTag()
                    if (tag == "EndpointReference") {
                        inEndpointRef = false
                    } else if (inMatch && tag == "ProbeMatch" && parser.depth == matchDepth) {
                        matches.add(
                            ParsedProbeMatch(
                                endpointAddress = endpointAddress,
                                types = types,
                                scopes = scopes,
                                xAddrs = xAddrs
                            )
                        )
                        inMatch = false
                    }
                }
            }
            eventType = parser.next()
        }
        return matches
    }

    fun parseSystemDateAndTime(pullParserProvider: PullParserProvider, xml: String): Instant? {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)

        var daylightSavings = false
        var tzString: String? = null
        var inUtc = false
        var inLocal = false

        var utcYear: Int? = null
        var utcMonth: Int? = null
        var utcDay: Int? = null
        var utcHour: Int? = null
        var utcMinute: Int? = null
        var utcSecond: Int? = null

        var localYear: Int? = null
        var localMonth: Int? = null
        var localDay: Int? = null
        var localHour: Int? = null
        var localMinute: Int? = null
        var localSecond: Int? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (val tag = parser.localTag()) {
                        "DaylightSavings" -> daylightSavings = parser.nextTextSafe().trim().equals("true", ignoreCase = true)
                        "TZ" -> tzString = parser.nextTextSafe().trim().takeIf { it.isNotEmpty() }
                        "UTCDateTime" -> inUtc = true
                        "LocalDateTime" -> inLocal = true
                        "Year", "Month", "Day", "Hour", "Minute", "Second" -> {
                            val num = parser.nextTextSafe().trim().toIntOrNull()
                            if (inUtc) {
                                when (tag) {
                                    "Year" -> utcYear = num
                                    "Month" -> utcMonth = num
                                    "Day" -> utcDay = num
                                    "Hour" -> utcHour = num
                                    "Minute" -> utcMinute = num
                                    "Second" -> utcSecond = num
                                }
                            } else if (inLocal) {
                                when (tag) {
                                    "Year" -> localYear = num
                                    "Month" -> localMonth = num
                                    "Day" -> localDay = num
                                    "Hour" -> localHour = num
                                    "Minute" -> localMinute = num
                                    "Second" -> localSecond = num
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.localTag()) {
                        "UTCDateTime" -> inUtc = false
                        "LocalDateTime" -> inLocal = false
                    }
                }
            }
            eventType = parser.next()
        }

        if (utcYear != null && utcMonth != null && utcDay != null &&
            utcHour != null && utcMinute != null && utcSecond != null
        ) {
            runCatching {
                return ZonedDateTime.of(
                    utcYear,
                    utcMonth,
                    utcDay,
                    utcHour,
                    utcMinute,
                    utcSecond,
                    0,
                    ZoneOffset.UTC
                ).toInstant()
            }
        }

        if (localYear != null && localMonth != null && localDay != null &&
            localHour != null && localMinute != null && localSecond != null
        ) {
            runCatching {
                val localDt = LocalDateTime.of(
                    localYear,
                    localMonth,
                    localDay,
                    localHour,
                    localMinute,
                    localSecond
                )
                return resolveLocalWithTz(localDt, tzString, daylightSavings)
            }
        }

        return null
    }

    internal fun resolveLocalWithTz(
        localDt: LocalDateTime,
        tzString: String?,
        daylightSavings: Boolean
    ): Instant {
        if (tzString.isNullOrBlank()) {
            return localDt.toInstant(ZoneOffset.UTC)
        }
        val trimmed = tzString.trim()
        if (trimmed.contains('/')) {
            runCatching {
                return localDt.atZone(ZoneId.of(trimmed)).toInstant()
            }
        }
        val posixOffsetSeconds = parsePosixTzWestOffsetSeconds(trimmed, daylightSavings)
        if (posixOffsetSeconds != null) {
            return localDt.toInstant(ZoneOffset.UTC).plusSeconds(posixOffsetSeconds)
        }
        return localDt.toInstant(ZoneOffset.UTC)
    }

    /**
     * Parses POSIX TZ strings like "UTC0", "EST5", "EST5EDT", "CET-1", "IST-5:30", "GMT+8".
     * Per POSIX standard, positive offset is WEST of UTC (so UTC = local + offset).
     */
    internal fun parsePosixTzWestOffsetSeconds(tz: String, daylightSavings: Boolean): Long? {
        val posixRegex = Regex(
            """^(?:<[^>]+>|[A-Za-z]+)([+-]?\d{1,2}(?::\d{1,2}(?::\d{1,2})?)?)(?:(?:<[^>]+>|([A-Za-z]+))([+-]?\d{1,2}(?::\d{1,2}(?::\d{1,2})?)?)?)?.*$"""
        )
        val match = posixRegex.matchEntire(tz.trim()) ?: return null
        val stdRaw = match.groupValues[1]
        val dstName = match.groupValues[2]
        val dstRaw = match.groupValues[3]

        val stdSec = parseOffsetHmsSeconds(stdRaw) ?: return null
        return if (daylightSavings && (dstName.isNotEmpty() || dstRaw.isNotEmpty())) {
            if (dstRaw.isNotEmpty()) {
                parseOffsetHmsSeconds(dstRaw) ?: (stdSec - 3600L)
            } else {
                stdSec - 3600L
            }
        } else {
            stdSec
        }
    }

    private fun parseOffsetHmsSeconds(raw: String): Long? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        var sign = 1L
        if (s[0] == '-') {
            sign = -1L
            s = s.substring(1)
        } else if (s[0] == '+') {
            s = s.substring(1)
        }
        val parts = s.split(':')
        if (parts.size > 3) return null
        val hours = parts[0].toLongOrNull() ?: return null
        val minutes = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        val seconds = parts.getOrNull(2)?.toLongOrNull() ?: 0L
        return sign * (hours * 3600L + minutes * 60L + seconds)
    }

    fun parseGetServices(pullParserProvider: PullParserProvider, xml: String): ParsedServices {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var inService = false
        var serviceDepth = 0
        var namespace: String? = null
        var xAddr: String? = null
        var pullPointCap: Boolean? = null

        var media2Url: String? = null
        var media1Url: String? = null
        var ptzUrl: String? = null
        var eventsUrl: String? = null
        var wsPullPointSupport: Boolean? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    if (!inService && tag == "Service") {
                        inService = true
                        serviceDepth = parser.depth
                        namespace = null
                        xAddr = null
                        pullPointCap = null
                    } else if (inService) {
                        when (tag) {
                            "Namespace" -> namespace = parser.nextTextSafe().trim()
                            "XAddr" -> xAddr = parser.nextTextSafe().trim()
                            "Capabilities" -> {
                                val attr = parser.getAttributeValue(null, "WSPullPointSupport")
                                if (attr != null) {
                                    pullPointCap = attr.trim().equals("true", ignoreCase = true)
                                }
                            }
                            "WSPullPointSupport" -> {
                                pullPointCap = parser.nextTextSafe().trim().equals("true", ignoreCase = true)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (inService && parser.localTag() == "Service" && parser.depth == serviceDepth) {
                        val ns = namespace?.trim()
                        val url = xAddr?.trim()?.takeIf { it.isNotEmpty() }
                        when (ns) {
                            "http://www.onvif.org/ver20/media/wsdl" -> if (media2Url == null) media2Url = url
                            "http://www.onvif.org/ver10/media/wsdl" -> if (media1Url == null) media1Url = url
                            "http://www.onvif.org/ver20/ptz/wsdl" -> if (ptzUrl == null) ptzUrl = url
                            "http://www.onvif.org/ver10/events/wsdl" -> {
                                if (eventsUrl == null) eventsUrl = url
                                if (pullPointCap != null) wsPullPointSupport = pullPointCap
                            }
                        }
                        inService = false
                    }
                }
            }
            eventType = parser.next()
        }

        return ParsedServices(
            media2Url = media2Url,
            media1Url = media1Url,
            ptzUrl = ptzUrl,
            eventsUrl = eventsUrl,
            wsPullPointSupport = wsPullPointSupport
        )
    }

    fun parseGetCapabilities(pullParserProvider: PullParserProvider, xml: String): ParsedServices {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var currentSection: String? = null
        var sectionDepth = 0
        var media1Url: String? = null
        var ptzUrl: String? = null
        var eventsUrl: String? = null
        var wsPullPointSupport: Boolean? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    if (currentSection == null && (tag == "Media" || tag == "PTZ" || tag == "Events")) {
                        currentSection = tag
                        sectionDepth = parser.depth
                    } else if (currentSection != null) {
                        when (tag) {
                            "XAddr" -> {
                                val url = parser.nextTextSafe().trim().takeIf { it.isNotEmpty() }
                                when (currentSection) {
                                    "Media" -> if (media1Url == null) media1Url = url
                                    "PTZ" -> if (ptzUrl == null) ptzUrl = url
                                    "Events" -> if (eventsUrl == null) eventsUrl = url
                                }
                            }
                            "WSPullPointSupport" -> {
                                if (currentSection == "Events") {
                                    wsPullPointSupport = parser.nextTextSafe().trim().equals("true", ignoreCase = true)
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (currentSection != null && parser.localTag() == currentSection && parser.depth == sectionDepth) {
                        currentSection = null
                    }
                }
            }
            eventType = parser.next()
        }

        return ParsedServices(
            media1Url = media1Url,
            ptzUrl = ptzUrl,
            eventsUrl = eventsUrl,
            wsPullPointSupport = wsPullPointSupport
        )
    }

    fun parseProfiles(pullParserProvider: PullParserProvider, xml: String): List<ParsedProfile> {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        val profiles = mutableListOf<ParsedProfile>()

        var inProfile = false
        var profileDepth = 0
        var token: String? = null
        var inVideoEncoder = false
        var videoEncoderDepth = 0
        var inResolution = false
        var width = 0
        var height = 0
        var bitrateLimit = 0
        var videoEncoding: String? = null
        var hasPtzConfig = false
        var ptzConfigToken: String? = null
        var hasDefaultPtzTimeout = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    if (!inProfile && tag == "Profiles") {
                        inProfile = true
                        profileDepth = parser.depth
                        token = parser.getAttributeValue(null, "token")?.trim()
                        inVideoEncoder = false
                        inResolution = false
                        width = 0
                        height = 0
                        bitrateLimit = 0
                        videoEncoding = null
                        hasPtzConfig = false
                        ptzConfigToken = null
                        hasDefaultPtzTimeout = false
                    } else if (inProfile) {
                        when (tag) {
                            "VideoEncoderConfiguration", "VideoEncoder" -> {
                                inVideoEncoder = true
                                videoEncoderDepth = parser.depth
                            }
                            "Encoding" -> if (inVideoEncoder && videoEncoding == null) {
                                videoEncoding = parser.nextTextSafe().trim().takeIf { it.isNotEmpty() }
                            }
                            "Resolution" -> if (inVideoEncoder) inResolution = true
                            "Width" -> if (inVideoEncoder && inResolution) {
                                width = parser.nextTextSafe().trim().toIntOrNull() ?: width
                            }
                            "Height" -> if (inVideoEncoder && inResolution) {
                                height = parser.nextTextSafe().trim().toIntOrNull() ?: height
                            }
                            "BitrateLimit" -> if (inVideoEncoder) {
                                bitrateLimit = parser.nextTextSafe().trim().toIntOrNull() ?: bitrateLimit
                            }
                            "PTZConfiguration", "PTZ" -> {
                                hasPtzConfig = true
                                val cfgToken = parser.getAttributeValue(null, "token")?.trim()
                                if (!cfgToken.isNullOrEmpty()) {
                                    ptzConfigToken = cfgToken
                                }
                            }
                            "DefaultPTZTimeout" -> {
                                if (hasPtzConfig && parser.nextTextSafe().trim().isNotEmpty()) {
                                    hasDefaultPtzTimeout = true
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.localTag()
                    if (inProfile) {
                        when (tag) {
                            "Resolution" -> inResolution = false
                            "VideoEncoderConfiguration", "VideoEncoder" -> {
                                if (inVideoEncoder && parser.depth == videoEncoderDepth) {
                                    inVideoEncoder = false
                                }
                            }
                            "Profiles" -> {
                                if (parser.depth == profileDepth) {
                                    val t = token
                                    if (!t.isNullOrEmpty()) {
                                        profiles.add(
                                            ParsedProfile(
                                                token = t,
                                                width = width,
                                                height = height,
                                                bitrateLimit = bitrateLimit,
                                                hasPtzConfig = hasPtzConfig,
                                                ptzConfigToken = ptzConfigToken,
                                                hasDefaultPtzTimeout = hasDefaultPtzTimeout,
                                                videoEncoding = videoEncoding
                                            )
                                        )
                                    }
                                    inProfile = false
                                }
                            }
                        }
                    }
                }
            }
            eventType = parser.next()
        }
        return profiles
    }

    fun parseStreamUri(pullParserProvider: PullParserProvider, xml: String): String? {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG && parser.localTag() == "Uri") {
                return parser.nextTextSafe().trim().takeIf { it.isNotEmpty() }
            }
            eventType = parser.next()
        }
        return null
    }

    fun parsePtzConfigurationOptions(pullParserProvider: PullParserProvider, xml: String): ParsedPtzOptions {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var inContinuousPanTilt = false
        var inXRange = false
        var inYRange = false
        var panMin = -1f
        var panMax = 1f
        var tiltMin = -1f
        var tiltMax = 1f
        var sawTimeoutElement = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.localTag()) {
                        "ContinuousPanTiltVelocitySpace" -> inContinuousPanTilt = true
                        "XRange" -> if (inContinuousPanTilt) inXRange = true
                        "YRange" -> if (inContinuousPanTilt) inYRange = true
                        "Min" -> {
                            val v = parser.nextTextSafe().trim().toFloatOrNull()
                            if (v != null) {
                                if (inXRange) panMin = v else if (inYRange) tiltMin = v
                            }
                        }
                        "Max" -> {
                            val v = parser.nextTextSafe().trim().toFloatOrNull()
                            if (v != null) {
                                if (inXRange) panMax = v else if (inYRange) tiltMax = v
                            }
                        }
                        "PTZTimeout" -> sawTimeoutElement = true
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.localTag()) {
                        "XRange" -> inXRange = false
                        "YRange" -> inYRange = false
                        "ContinuousPanTiltVelocitySpace" -> inContinuousPanTilt = false
                    }
                }
            }
            eventType = parser.next()
        }

        if (panMin > panMax) {
            val tmp = panMin
            panMin = panMax
            panMax = tmp
        }
        if (tiltMin > tiltMax) {
            val tmp = tiltMin
            tiltMin = tiltMax
            tiltMax = tmp
        }

        return ParsedPtzOptions(
            panMin = panMin,
            panMax = panMax,
            tiltMin = tiltMin,
            tiltMax = tiltMax,
            ptzTimeoutSupported = sawTimeoutElement
        )
    }

    fun parseCreatePullPointSubscription(
        pullParserProvider: PullParserProvider,
        xml: String
    ): ParsedSubscription {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var inSubRef = false
        var subAddress: String? = null
        var currentTime: Instant? = null
        var terminationTime: Instant? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.localTag()) {
                        "SubscriptionReference" -> inSubRef = true
                        "Address" -> if (inSubRef && subAddress == null) {
                            subAddress = parser.nextTextSafe().trim().takeIf { it.isNotEmpty() }
                        }
                        "CurrentTime" -> if (currentTime == null) {
                            currentTime = parseIsoInstant(parser.nextTextSafe())
                        }
                        "TerminationTime" -> if (terminationTime == null) {
                            terminationTime = parseIsoInstant(parser.nextTextSafe())
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localTag() == "SubscriptionReference") inSubRef = false
                }
            }
            eventType = parser.next()
        }

        return ParsedSubscription(
            subscriptionAddress = subAddress,
            currentTime = currentTime,
            terminationTime = terminationTime
        )
    }

    fun parseRenewResponse(pullParserProvider: PullParserProvider, xml: String): Pair<Instant?, Instant?> {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var currentTime: Instant? = null
        var terminationTime: Instant? = null
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG) {
                when (parser.localTag()) {
                    "CurrentTime" -> if (currentTime == null) currentTime = parseIsoInstant(parser.nextTextSafe())
                    "TerminationTime" -> if (terminationTime == null) terminationTime = parseIsoInstant(parser.nextTextSafe())
                }
            }
            eventType = parser.next()
        }
        return currentTime to terminationTime
    }

    fun parsePullMessagesResponse(
        pullParserProvider: PullParserProvider,
        xml: String
    ): ParsedPullMessages {
        val parser = XmlHardening.openHardenedParser(pullParserProvider, xml)
        var currentTime: Instant? = null
        var terminationTime: Instant? = null
        val messages = mutableListOf<ParsedNotificationMessage>()

        var inNotification = false
        var notificationDepth = 0
        var topic: String? = null
        var propertyOp: String? = null
        var inData = false
        var dataDepth = 0
        var dataItems = linkedMapOf<String, String>()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    if (!inNotification) {
                        when (tag) {
                            "CurrentTime" -> if (currentTime == null) currentTime = parseIsoInstant(parser.nextTextSafe())
                            "TerminationTime" -> if (terminationTime == null) terminationTime = parseIsoInstant(parser.nextTextSafe())
                            "NotificationMessage" -> {
                                inNotification = true
                                notificationDepth = parser.depth
                                topic = null
                                propertyOp = null
                                inData = false
                                dataItems = linkedMapOf()
                            }
                        }
                    } else {
                        when (tag) {
                            "Topic" -> if (topic == null) {
                                topic = parser.nextTextSafe().trim().takeIf { it.isNotEmpty() }
                            }
                            "Message" -> {
                                val op = parser.getAttributeValue(null, "PropertyOperation")?.trim()
                                if (!op.isNullOrEmpty()) {
                                    propertyOp = op
                                }
                            }
                            "Data" -> {
                                inData = true
                                dataDepth = parser.depth
                            }
                            "SimpleItem" -> if (inData) {
                                val name = parser.getAttributeValue(null, "Name")?.trim()
                                val value = parser.getAttributeValue(null, "Value")?.trim()
                                if (!name.isNullOrEmpty() && value != null) {
                                    dataItems[name] = value
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.localTag()
                    if (inNotification) {
                        if (inData && tag == "Data" && parser.depth == dataDepth) {
                            inData = false
                        } else if (tag == "NotificationMessage" && parser.depth == notificationDepth) {
                            messages.add(
                                ParsedNotificationMessage(
                                    topic = topic,
                                    propertyOperation = propertyOp,
                                    dataItems = dataItems
                                )
                            )
                            inNotification = false
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        return ParsedPullMessages(
            currentTime = currentTime,
            terminationTime = terminationTime,
            messages = messages
        )
    }

    internal fun parseIsoInstant(raw: String?): Instant? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching { Instant.parse(trimmed) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(trimmed).toInstant() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC) }.getOrNull()
    }

    private fun splitWhitespace(raw: String): List<String> =
        raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun XmlPullParser.localTag(): String = name.substringAfter(':')

    private fun XmlPullParser.nextTextSafe(): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (next()) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> text?.let { sb.append(it) }
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return sb.toString()
    }
}

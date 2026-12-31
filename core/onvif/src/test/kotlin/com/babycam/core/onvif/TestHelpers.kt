/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import com.babycam.core.model.ClockProvider
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.security.LanPolicy
import org.kxml2.io.KXmlParser
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

internal object TestFixtures {
    fun load(name: String): String {
        val stream = TestFixtures::class.java.classLoader
            ?.getResourceAsStream("fixtures/$name")
            ?: error("Missing test fixture: fixtures/$name")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}

internal class FakeClockProvider(
    var currentInstant: Instant = Instant.parse("2026-12-30T14:30:00Z"),
    var currentZone: ZoneId = ZoneOffset.UTC
) : ClockProvider {
    override fun now(): Instant = currentInstant
    override fun zoneId(): ZoneId = currentZone
}

internal class FakeMonotonicClock(
    var elapsedMs: Long = 10_000L
) : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = elapsedMs
}

internal fun kxmlPullParserProvider(): PullParserProvider = PullParserProvider { KXmlParser() }

internal val testLoopbackLanPolicy = LanPolicy(allowLoopbackForTesting = true)

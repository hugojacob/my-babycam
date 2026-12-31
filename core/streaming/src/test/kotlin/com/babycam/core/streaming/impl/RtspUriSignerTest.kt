/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import com.babycam.core.model.security.LanPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtspUriSignerTest {

    @Test
    fun `sign validates LAN host strips existing userInfo and injects RFC 3986 encoded credentials`() {
        val result = RtspUriSigner.sign(
            baseUri = "rtsp://olduser:oldpass@192.168.1.50:554/stream1?audio=1",
            username = "cam admin",
            password = "p@ss:word/1#2%3+4"
        )

        assertTrue(result.isSuccess)
        val signed = result.getOrThrow()
        assertEquals(
            "rtsp://cam%20admin:p%40ss%3Aword%2F1%232%253%2B4@192.168.1.50:554/stream1?audio=1",
            signed
        )
        assertFalse(signed.contains("olduser"))
        assertFalse(signed.contains("oldpass"))
        assertFalse(signed.contains("cam+admin"))
    }

    @Test
    fun `sign rejects DNS hostnames public WAN IPs and default loopback`() {
        assertTrue(
            RtspUriSigner.sign("rtsp://camera.local:554/stream1", "u", "p").isFailure
        )
        assertTrue(
            RtspUriSigner.sign("rtsp://8.8.8.8:554/stream1", "u", "p").isFailure
        )
        assertTrue(
            RtspUriSigner.sign("rtsp://127.0.0.1:8554/stream1", "u", "p").isFailure
        )
    }

    @Test
    fun `sign allows loopback only when LanPolicy enables it for testing`() {
        val result = RtspUriSigner.sign(
            baseUri = "rtsp://127.0.0.1:8554/nursery",
            username = "baby cam",
            password = "secret!",
            lanPolicy = LanPolicy(allowLoopbackForTesting = true)
        )

        assertTrue(result.isSuccess)
        assertEquals("rtsp://baby%20cam:secret%21@127.0.0.1:8554/nursery", result.getOrThrow())
    }

    @Test
    fun `percentEncodeRfc3986 preserves unreserved characters and encodes spaces as percent 20`() {
        assertEquals("Az09-._~", RtspUriSigner.percentEncodeRfc3986("Az09-._~"))
        assertEquals("hello%20world%2Bplus", RtspUriSigner.percentEncodeRfc3986("hello world+plus"))
    }

    @Test
    fun `redact masks RTSP credentials via LogSanitizer`() {
        val signed = RtspUriSigner.sign(
            baseUri = "rtsp://192.168.1.50:554/stream1",
            username = "camuser",
            password = "supersecretpassword"
        ).getOrThrow()

        val redacted = RtspUriSigner.redact("Failed connecting to $signed")
        assertEquals("Failed connecting to rtsp://***@192.168.1.50:554/stream1", redacted)
        assertFalse(redacted.contains("supersecretpassword"))
        assertFalse(redacted.contains("camuser"))
    }
}

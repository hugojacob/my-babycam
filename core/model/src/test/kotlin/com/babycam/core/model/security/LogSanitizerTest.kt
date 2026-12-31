/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LogSanitizerTest {

    @Test
    fun `redacts rtsp and rtsps credentials`() {
        val raw = "Failed connecting to rtsp://cam_user:s3cr3t%40Pass@192.168.1.50:554/stream1 and rtsps://admin:pw@10.0.0.5/s2"
        val redacted = LogSanitizer.redact(raw)

        assertFalse(redacted.contains("cam_user"))
        assertFalse(redacted.contains("s3cr3t"))
        assertFalse(redacted.contains("admin"))
        assertFalse(redacted.contains("pw@"))
        assertEquals(
            "Failed connecting to rtsp://***@192.168.1.50:554/stream1 and rtsps://***@10.0.0.5/s2",
            redacted
        )
    }

    @Test
    fun `redacts wsse Username Password and Nonce XML tags`() {
        val soap = """
            <wsse:UsernameToken>
              <wsse:Username>tapo_admin</wsse:Username>
              <wsse:Password Type="http://docs.oasis-open.org/...#PasswordDigest">superSecretDigest==</wsse:Password>
              <wsse:Nonce EncodingType="http://docs.oasis-open.org/...#Base64Binary">rawNonce123==</wsse:Nonce>
            </wsse:UsernameToken>
        """.trimIndent()

        val redacted = LogSanitizer.redact(soap)
        assertFalse(redacted.contains("tapo_admin"))
        assertFalse(redacted.contains("superSecretDigest"))
        assertFalse(redacted.contains("rawNonce123"))
        assertTrue(redacted.contains("<wsse:Username>***</wsse:Username>"))
        assertTrue(redacted.contains("""<wsse:Password Type="http://docs.oasis-open.org/...#PasswordDigest">***</wsse:Password>"""))
        assertTrue(redacted.contains("""<wsse:Nonce EncodingType="http://docs.oasis-open.org/...#Base64Binary">***</wsse:Nonce>"""))
    }

    @Test
    fun `redacts Authorization Proxy-Authorization and Digest username`() {
        val headers = """
            Authorization: Digest username="cam_owner", realm="TP-Link", nonce="abc", response="deadbeef"
            Proxy-Authorization: Basic dXNlcjpwYXNz
            Challenge log: Digest username="secret_cam_user", qop="auth"
        """.trimIndent()

        val redacted = LogSanitizer.redact(headers)
        assertFalse(redacted.contains("cam_owner"))
        assertFalse(redacted.contains("deadbeef"))
        assertFalse(redacted.contains("dXNlcjpwYXNz"))
        assertFalse(redacted.contains("secret_cam_user"))
        assertTrue(redacted.contains("Authorization: ***"))
        assertTrue(redacted.contains("Proxy-Authorization: ***"))
        assertTrue(redacted.contains("""Digest username="***", qop="auth""""))
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LocalSubnetValidator
import com.babycam.core.model.security.LogSanitizer
import java.net.URI
import java.nio.charset.StandardCharsets

/**
 * Validates LAN RTSP URIs via [LocalSubnetValidator], strips any pre-existing userInfo, injects
 * strict RFC 3986 percent-encoded `username:password@` (`%20`, never `+`), and redacts sensitive
 * credentials from logs/diagnostics using [LogSanitizer.redact].
 */
object RtspUriSigner {

    private const val HEX_CHARS = "0123456789ABCDEF"

    fun sign(
        baseUri: String,
        username: String,
        password: String,
        lanPolicy: LanPolicy = LanPolicy()
    ): Result<String> {
        val validatedUri = LocalSubnetValidator.validateLanRtspUri(baseUri, lanPolicy)
            .getOrElse { return Result.failure(it) }

        val parsed = runCatching { URI(validatedUri) }
            .getOrElse { return Result.failure(IllegalArgumentException("Malformed RTSP URI", it)) }

        val scheme = parsed.scheme?.lowercase()
            ?: return Result.failure(IllegalArgumentException("Missing RTSP scheme"))
        val host = parsed.host
            ?: return Result.failure(IllegalArgumentException("Missing RTSP host"))
        val portSegment = if (parsed.port != -1) ":${parsed.port}" else ""
        val pathSegment = parsed.rawPath.orEmpty()
        val querySegment = parsed.rawQuery?.let { "?$it" }.orEmpty()
        val fragmentSegment = parsed.rawFragment?.let { "#$it" }.orEmpty()

        val userInfoSegment = if (username.isNotEmpty() || password.isNotEmpty()) {
            val encodedUser = percentEncodeRfc3986(username)
            val encodedPass = percentEncodeRfc3986(password)
            "$encodedUser:$encodedPass@"
        } else {
            ""
        }

        return Result.success(
            "$scheme://$userInfoSegment$host$portSegment$pathSegment$querySegment$fragmentSegment"
        )
    }

    /**
     * Strict RFC 3986 percent-encoding using unreserved set:
     * `ALPHA / DIGIT / "-" / "." / "_" / "~"`.
     * Spaces always encode as `%20` (never `+`).
     */
    fun percentEncodeRfc3986(value: String): String {
        if (value.isEmpty()) return ""
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 3)
        for (byte in bytes) {
            val unsigned = byte.toInt() and 0xFF
            if (isRfc3986Unreserved(unsigned)) {
                sb.append(unsigned.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_CHARS[unsigned ushr 4])
                sb.append(HEX_CHARS[unsigned and 0x0F])
            }
        }
        return sb.toString()
    }

    fun redact(text: String): String = LogSanitizer.redact(text)

    private fun isRfc3986Unreserved(codePoint: Int): Boolean =
        (codePoint in 'A'.code..'Z'.code) ||
            (codePoint in 'a'.code..'z'.code) ||
            (codePoint in '0'.code..'9'.code) ||
            codePoint == '-'.code ||
            codePoint == '.'.code ||
            codePoint == '_'.code ||
            codePoint == '~'.code
}

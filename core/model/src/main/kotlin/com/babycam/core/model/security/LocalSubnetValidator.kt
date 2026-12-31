/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model.security

import java.net.URI

object LocalSubnetValidator {

    private const val MIN_PORT = 1
    private const val MAX_PORT = 65535

    /**
     * Strictly parses an IPv4 dotted-quad literal without DNS resolution.
     * Rejects DNS hostnames (blocking DNS-rebinding SSRF), IPv6 literals, leading-zero octets,
     * and non-decimal forms.
     *
     * Accepts RFC 1918 IPv4 literals:
     * - 10.0.0.0/8 (including Android Emulator host alias 10.0.2.2)
     * - 172.16.0.0/12
     * - 192.168.0.0/16
     * Conditionally accepts:
     * - 127.0.0.0/8 iff policy.allowLoopbackForTesting == true
     * - 169.254.0.0/16 iff policy.allowLinkLocalIfWifiIsLinkLocal == true
     */
    fun isAllowedLanHost(host: String, policy: LanPolicy = LanPolicy()): Boolean {
        val octets = parseStrictIpv4Octets(host) ?: return false
        val b0 = octets[0]
        val b1 = octets[1]

        // 10.0.0.0/8
        if (b0 == 10) return true
        // 172.16.0.0/12
        if (b0 == 172 && b1 in 16..31) return true
        // 192.168.0.0/16
        if (b0 == 192 && b1 == 168) return true
        // 127.0.0.0/8
        if (b0 == 127) return policy.allowLoopbackForTesting
        // 169.254.0.0/16
        if (b0 == 169 && b1 == 254) return policy.allowLinkLocalIfWifiIsLinkLocal

        return false
    }

    fun validateLanHttpUrl(url: String, policy: LanPolicy = LanPolicy()): Result<String> =
        validateSchemeAndHost(
            raw = url,
            allowedSchemes = setOf("http", "https"),
            policy = policy
        )

    fun validateLanRtspUri(uri: String, policy: LanPolicy = LanPolicy()): Result<String> =
        validateSchemeAndHost(
            raw = uri,
            allowedSchemes = setOf("rtsp", "rtsps"),
            policy = policy
        )

    /**
     * Normalizes an ONVIF SubscriptionReference transport URL by rewriting its host and port
     * to (cameraHost, cameraPort) while preserving scheme (http/https), path, query, and fragment.
     * Enforces LocalSubnetValidator against cameraHost without performing DNS resolution.
     */
    fun normalizeSubscriptionTransportUrl(
        subAddress: String,
        cameraHost: String,
        cameraPort: Int,
        policy: LanPolicy = LanPolicy()
    ): Result<String> {
        if (!isAllowedLanHost(cameraHost, policy)) {
            return Result.failure(IllegalArgumentException("Camera host is not an allowed LAN IPv4 literal: $cameraHost"))
        }
        if (cameraPort !in MIN_PORT..MAX_PORT) {
            return Result.failure(IllegalArgumentException("Camera port out of range: $cameraPort"))
        }

        val trimmed = subAddress.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Subscription address is blank"))
        }

        val parsed = runCatching { URI(trimmed) }.getOrElse {
            return Result.failure(IllegalArgumentException("Malformed subscription URI", it))
        }

        val scheme = parsed.scheme?.lowercase()
            ?: return Result.failure(IllegalArgumentException("Missing URI scheme"))
        if (scheme != "http" && scheme != "https") {
            return Result.failure(IllegalArgumentException("Unsupported subscription scheme: $scheme"))
        }
        if (parsed.rawAuthority.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Missing authority in subscription URI"))
        }
        if (parsed.rawUserInfo != null) {
            return Result.failure(IllegalArgumentException("Subscription URI must not contain userinfo"))
        }

        val path = parsed.rawPath.orEmpty().ifEmpty { "/" }
        val querySuffix = parsed.rawQuery?.let { "?$it" }.orEmpty()
        val fragmentSuffix = parsed.rawFragment?.let { "#$it" }.orEmpty()

        return Result.success("$scheme://$cameraHost:$cameraPort$path$querySuffix$fragmentSuffix")
    }

    private fun validateSchemeAndHost(
        raw: String,
        allowedSchemes: Set<String>,
        policy: LanPolicy
    ): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("URI is blank"))
        }

        val parsed = runCatching { URI(trimmed) }.getOrElse {
            return Result.failure(IllegalArgumentException("Malformed URI", it))
        }

        val scheme = parsed.scheme?.lowercase()
            ?: return Result.failure(IllegalArgumentException("Missing URI scheme"))
        if (scheme !in allowedSchemes) {
            return Result.failure(IllegalArgumentException("Unsupported scheme: $scheme"))
        }

        val host = extractLiteralHost(parsed)
            ?: return Result.failure(IllegalArgumentException("Missing or unparseable host"))

        if (!isAllowedLanHost(host, policy)) {
            return Result.failure(IllegalArgumentException("Host is not an allowed LAN IPv4 literal: $host"))
        }

        val port = parsed.port
        if (port != -1 && port !in MIN_PORT..MAX_PORT) {
            return Result.failure(IllegalArgumentException("Port out of range: $port"))
        }

        return Result.success(trimmed)
    }

    private fun extractLiteralHost(uri: URI): String? {
        val directHost = uri.host
        if (!directHost.isNullOrEmpty()) {
            // Strip IPv6 brackets if any (though parseStrictIpv4Octets will reject IPv6 anyway)
            return directHost.removePrefix("[").removeSuffix("]")
        }
        return null
    }

    private fun parseStrictIpv4Octets(host: String): IntArray? {
        if (host.isEmpty() || host.length > 15) return null
        // Reject brackets, colons (IPv6), whitespace, or trailing/leading dots
        if (host.startsWith('.') || host.endsWith('.')) return null

        val parts = host.split('.')
        if (parts.size != 4) return null

        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return null
            // Reject leading zeros (e.g. "010" or "00") to avoid octal/ambiguous parsing
            if (part.length > 1 && part[0] == '0') return null
            var value = 0
            for (ch in part) {
                if (ch !in '0'..'9') return null
                value = value * 10 + (ch - '0')
            }
            if (value !in 0..255) return null
            octets[i] = value
        }
        return octets
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

class OnvifDigestAuthenticator(
    private val credentialsProvider: () -> Pair<String, String>
) : Authenticator {

    private val random = SecureRandom()
    private val ncCounter = AtomicInteger(1)

    override fun authenticate(route: Route?, response: Response): Request? {
        val challenges = parseDigestChallenges(response.headers("WWW-Authenticate"))
        if (challenges.isEmpty()) return null

        val challenge = challenges.firstOrNull {
            it["algorithm"]?.equals("SHA-256", ignoreCase = true) == true
        } ?: challenges.firstOrNull {
            val alg = it["algorithm"]
            alg == null ||
                alg.equals("MD5", ignoreCase = true) ||
                alg.equals("MD5-sess", ignoreCase = true) ||
                alg.equals("SHA-256-sess", ignoreCase = true)
        } ?: return null

        val isStale = challenge["stale"]?.equals("true", ignoreCase = true) == true
        val priorAuthHeader = response.request.header("Authorization")

        // Strict wrong-password loop break:
        // - If we already sent an Authorization header and server did NOT say stale=true, abort immediately.
        // - Even with stale=true, allow at most one stale retry in the response chain.
        if (priorAuthHeader != null) {
            if (!isStale) return null
            if (priorAuthCount(response) >= 2) return null
        }

        val realm = challenge["realm"] ?: return null
        val nonce = challenge["nonce"] ?: return null
        val opaque = challenge["opaque"]
        val rawAlgorithm = challenge["algorithm"]
        val qopRaw = challenge["qop"]

        val algorithmName = when {
            rawAlgorithm == null -> "MD5"
            rawAlgorithm.equals("MD5", ignoreCase = true) -> "MD5"
            rawAlgorithm.equals("MD5-sess", ignoreCase = true) -> "MD5"
            rawAlgorithm.equals("SHA-256", ignoreCase = true) -> "SHA-256"
            rawAlgorithm.equals("SHA-256-sess", ignoreCase = true) -> "SHA-256"
            else -> return null
        }
        val isSess = rawAlgorithm?.endsWith("-sess", ignoreCase = true) == true

        val qopTokens = qopRaw
            ?.split(',')
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val selectedQop = when {
            "auth" in qopTokens -> "auth"
            qopTokens.isEmpty() -> null
            else -> return null // auth-int not supported for SOAP streams without entity digest
        }

        val (username, password) = credentialsProvider()
        val url = response.request.url
        val digestUri = buildString {
            append(url.encodedPath.ifEmpty { "/" })
            url.encodedQuery?.let {
                append('?')
                append(it)
            }
        }
        val method = response.request.method

        val cnonceBytes = ByteArray(16).also { random.nextBytes(it) }
        val cnonce = cnonceBytes.toHexString()
        val nc = "%08x".format(ncCounter.getAndIncrement())

        var ha1 = hashHex(algorithmName, "$username:$realm:$password")
        if (isSess) {
            ha1 = hashHex(algorithmName, "$ha1:$nonce:$cnonce")
        }
        val ha2 = hashHex(algorithmName, "$method:$digestUri")

        val responseDigest = if (selectedQop != null) {
            hashHex(algorithmName, "$ha1:$nonce:$nc:$cnonce:$selectedQop:$ha2")
        } else {
            hashHex(algorithmName, "$ha1:$nonce:$ha2")
        }

        val headerValue = buildString {
            append("Digest ")
            append("""username="${escapeQuoted(username)}"""")
            append(""", realm="${escapeQuoted(realm)}"""")
            append(""", nonce="${escapeQuoted(nonce)}"""")
            append(""", uri="${escapeQuoted(digestUri)}"""")
            append(""", response="$responseDigest"""")
            if (rawAlgorithm != null) {
                append(", algorithm=$rawAlgorithm")
            }
            if (selectedQop != null) {
                append(", qop=$selectedQop")
                append(", nc=$nc")
                append(""", cnonce="$cnonce"""")
            }
            if (opaque != null) {
                append(""", opaque="${escapeQuoted(opaque)}"""")
            }
        }

        return response.request.newBuilder()
            .header("Authorization", headerValue)
            .build()
    }

    private fun priorAuthCount(response: Response): Int {
        var count = 0
        var curr: Response? = response
        while (curr != null) {
            if (curr.request.header("Authorization") != null) {
                count++
            }
            curr = curr.priorResponse
        }
        return count
    }

    private fun hashHex(algorithm: String, input: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(input.toByteArray(Charsets.UTF_8))
        return digest.toHexString()
    }

    private fun ByteArray.toHexString(): String {
        val chars = CharArray(size * 2)
        val hex = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    private fun escapeQuoted(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    internal fun parseDigestChallenges(headers: List<String>): List<Map<String, String>> {
        val results = mutableListOf<Map<String, String>>()
        for (header in headers) {
            val trimmed = header.trim()
            var searchPos = 0
            while (searchPos < trimmed.length) {
                val idx = indexOfDigestScheme(trimmed, searchPos)
                if (idx < 0) break

                var pos = idx + "Digest".length
                val map = linkedMapOf<String, String>()
                while (pos < trimmed.length) {
                    while (pos < trimmed.length && (trimmed[pos] == ',' || trimmed[pos].isWhitespace())) {
                        pos++
                    }
                    if (pos >= trimmed.length) break

                    // Check if a new auth scheme starts here (e.g., "Digest realm=..." or "Basic realm=...")
                    val nextSpace = trimmed.indexOfAny(charArrayOf(' ', '\t'), pos)
                    val nextEq = trimmed.indexOf('=', pos)
                    if (nextSpace in (pos + 1) until nextEq) {
                        val maybeScheme = trimmed.substring(pos, nextSpace).trim()
                        if (maybeScheme.equals("Digest", ignoreCase = true) ||
                            maybeScheme.equals("Basic", ignoreCase = true) ||
                            maybeScheme.equals("Bearer", ignoreCase = true)
                        ) {
                            break
                        }
                    }

                    if (nextEq < 0) {
                        pos = trimmed.length
                        break
                    }
                    val key = trimmed.substring(pos, nextEq).trim().lowercase()
                    pos = nextEq + 1
                    while (pos < trimmed.length && trimmed[pos].isWhitespace()) pos++
                    if (pos >= trimmed.length) break

                    val value = if (trimmed[pos] == '"') {
                        pos++
                        val sb = StringBuilder()
                        while (pos < trimmed.length && trimmed[pos] != '"') {
                            if (trimmed[pos] == '\\' && pos + 1 < trimmed.length) {
                                pos++
                            }
                            sb.append(trimmed[pos])
                            pos++
                        }
                        if (pos < trimmed.length && trimmed[pos] == '"') pos++
                        sb.toString()
                    } else {
                        val start = pos
                        while (pos < trimmed.length && trimmed[pos] != ',') pos++
                        trimmed.substring(start, pos).trim()
                    }
                    map[key] = value
                }
                if (map.isNotEmpty()) {
                    results.add(map)
                }
                searchPos = pos
            }
        }
        return results
    }

    private fun indexOfDigestScheme(header: String, startIndex: Int = 0): Int {
        var i = startIndex
        while (i < header.length) {
            if (header.regionMatches(i, "Digest", 0, 6, ignoreCase = true)) {
                val beforeOk = i == 0 || header[i - 1].isWhitespace() || header[i - 1] == ','
                val afterOk = i + 6 < header.length && header[i + 6].isWhitespace()
                if (beforeOk && afterOk) return i
            }
            i++
        }
        return -1
    }
}

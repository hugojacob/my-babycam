/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model.security

object LogSanitizer {

    private val rtspCredentialsRegex = Regex(
        pattern = """(rtsps?://)[^\s/@]+@""",
        option = RegexOption.IGNORE_CASE
    )

    private val wsseUsernameRegex = Regex(
        pattern = """<((?:[a-zA-Z0-9_-]+:)?)Username(\s[^>]*)?>.*?</\1Username>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val wssePasswordRegex = Regex(
        pattern = """<((?:[a-zA-Z0-9_-]+:)?)Password(\s[^>]*)?>.*?</\1Password>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val wsseNonceRegex = Regex(
        pattern = """<((?:[a-zA-Z0-9_-]+:)?)Nonce(\s[^>]*)?>.*?</\1Nonce>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val authHeaderRegex = Regex(
        pattern = """(?m)^((?:Proxy-)?Authorization\s*:\s*).*$""",
        option = RegexOption.IGNORE_CASE
    )

    private val inlineAuthHeaderRegex = Regex(
        pattern = """\b((?:Proxy-)?Authorization\s*:\s*)[^\r\n]+""",
        option = RegexOption.IGNORE_CASE
    )

    private val digestUsernameRegex = Regex(
        pattern = """\b(Digest\b[^\r\n]*?\busername\s*=\s*)(?:"[^"]*"|'[^']*'|[^\s,]+)""",
        option = RegexOption.IGNORE_CASE
    )

    fun redact(input: String): String {
        if (input.isEmpty()) return input

        var result = input
        result = rtspCredentialsRegex.replace(result) { match ->
            "${match.groupValues[1]}***@"
        }
        result = wsseUsernameRegex.replace(result) { match ->
            val prefix = match.groupValues[1]
            val attrs = match.groupValues[2]
            "<${prefix}Username$attrs>***</${prefix}Username>"
        }
        result = wssePasswordRegex.replace(result) { match ->
            val prefix = match.groupValues[1]
            val attrs = match.groupValues[2]
            "<${prefix}Password$attrs>***</${prefix}Password>"
        }
        result = wsseNonceRegex.replace(result) { match ->
            val prefix = match.groupValues[1]
            val attrs = match.groupValues[2]
            "<${prefix}Nonce$attrs>***</${prefix}Nonce>"
        }
        result = authHeaderRegex.replace(result) { match ->
            "${match.groupValues[1]}***"
        }
        result = inlineAuthHeaderRegex.replace(result) { match ->
            "${match.groupValues[1]}***"
        }
        result = digestUsernameRegex.replace(result) { match ->
            "${match.groupValues[1]}\"***\""
        }
        return result
    }
}

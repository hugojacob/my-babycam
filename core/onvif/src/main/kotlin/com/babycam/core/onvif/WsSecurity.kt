/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64

internal object WsSecurity {

    private val random = SecureRandom()

    fun buildSecurityHeader(
        username: String,
        password: String,
        now: Instant,
        clockOffsetMs: Long,
        nonceOverride: ByteArray? = null
    ): String {
        val nonceBytes = nonceOverride ?: ByteArray(16).also { random.nextBytes(it) }
        val created = now.plusMillis(clockOffsetMs).truncatedTo(ChronoUnit.SECONDS)
        val createdIso = DateTimeFormatter.ISO_INSTANT.format(created)

        val digestInput = nonceBytes +
            createdIso.toByteArray(Charsets.UTF_8) +
            password.toByteArray(Charsets.UTF_8)
        val sha1 = MessageDigest.getInstance("SHA-1").digest(digestInput)

        val encoder = Base64.getEncoder()
        val passwordDigest = encoder.encodeToString(sha1)
        val nonceBase64 = encoder.encodeToString(nonceBytes)

        return """
            <wsse:Security xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
                           xmlns:wsu="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
                           s:mustUnderstand="1">
              <wsse:UsernameToken>
                <wsse:Username>${XmlHardening.escapeXml(username)}</wsse:Username>
                <wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">${XmlHardening.escapeXml(passwordDigest)}</wsse:Password>
                <wsse:Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">${XmlHardening.escapeXml(nonceBase64)}</wsse:Nonce>
                <wsu:Created>${XmlHardening.escapeXml(createdIso)}</wsu:Created>
              </wsse:UsernameToken>
            </wsse:Security>
        """.trimIndent()
    }
}

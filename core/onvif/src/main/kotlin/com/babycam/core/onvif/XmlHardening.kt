/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.StringReader

internal object XmlHardening {

    const val MAX_SOAP_RESPONSE_BYTES: Int = 256 * 1024 // 256 KB

    private val forbiddenDtdRegex = Regex(
        pattern = """<!(?:DOCTYPE|ENTITY)\b""",
        option = RegexOption.IGNORE_CASE
    )

    fun validateXmlBytes(bytes: ByteArray): String {
        if (bytes.size > MAX_SOAP_RESPONSE_BYTES) {
            throw OnvifXmlSecurityException(
                "ONVIF XML response exceeds maximum allowed size (${bytes.size} > $MAX_SOAP_RESPONSE_BYTES bytes)"
            )
        }
        val text = bytes.toString(Charsets.UTF_8)
        validateXmlString(text)
        return text
    }

    fun validateXmlString(xml: String) {
        val byteLen = xml.toByteArray(Charsets.UTF_8).size
        if (byteLen > MAX_SOAP_RESPONSE_BYTES) {
            throw OnvifXmlSecurityException(
                "ONVIF XML response exceeds maximum allowed size ($byteLen > $MAX_SOAP_RESPONSE_BYTES bytes)"
            )
        }
        if (forbiddenDtdRegex.containsMatchIn(xml)) {
            throw OnvifXmlSecurityException(
                "Rejected ONVIF XML containing forbidden DTD/ENTITY declaration"
            )
        }
    }

    fun openHardenedParser(pullParserProvider: PullParserProvider, xml: String): XmlPullParser {
        validateXmlString(xml)
        val parser = pullParserProvider.newPullParser()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        } catch (_: XmlPullParserException) {
            // Some minimal parsers may not support toggling namespace processing
        }
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (_: XmlPullParserException) {
            // Pre-parse regex already blocks <!DOCTYPE / <!ENTITY
        }
        parser.setInput(StringReader(xml))
        return parser
    }

    fun escapeXml(value: String): String {
        if (value.isEmpty()) return value
        val sb = StringBuilder(value.length + 16)
        for (ch in value) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LocalSubnetValidator
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.nio.charset.StandardCharsets
import javax.net.SocketFactory

/**
 * Sanitizes Tapo C200/C210/C225 RTSP DESCRIBE SDP payloads so Media3's SessionDescriptionParser
 * never chokes on `m=application/TP-Link 0 RTP/AVP smart/1/90000` sections, malformed `a=`
 * attribute lines, or off-LAN `a=control:rtsp(s)://...` redirections while preserving all valid
 * H.264/H.265/PCMU/PCMA/AAC tracks.
 */
object TapoSdpSanitizer {

    // Mirrors Media3 SessionDescriptionParser's attribute token rules.
    private val sdpLineRegex = Regex("""^([a-z])=\s?(.+)$""")
    private val validAttributeValueRegex = Regex(
        """^([\x21\x23-\x27\x2a\x2b\x2d\x2e\x30-\x39\x41-\x5a\x5e-\x7e]+)(?::(.*))?$"""
    )
    private val mediaDescriptionRegex = Regex("""^(\S+)\s+(\S+)\s+(\S+)\s+(.+)$""")
    private val headerTerminator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
    private val contentLengthHeaderRegex = Regex("""(?im)^Content-Length\s*:\s*(\d+)\s*$""")
    private val contentTypeSdpRegex = Regex("""(?im)^Content-Type\s*:\s*application/sdp\b.*$""")

    fun sanitize(rawSdp: String, lanPolicy: LanPolicy = LanPolicy()): String {
        if (rawSdp.isBlank()) return ""

        val lines = rawSdp.replace("\r\n", "\n").replace("\r", "\n").split('\n')
        val out = ArrayList<String>(lines.size)
        var inSkippedMediaSection = false

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("m=")) {
                val mediaValue = line.removePrefix("m=").trim()
                inSkippedMediaSection = shouldSkipMediaSection(mediaValue)
                if (!inSkippedMediaSection) {
                    out.add("m=$mediaValue")
                }
                continue
            }

            if (inSkippedMediaSection) {
                continue
            }

            if (line == "i=") {
                out.add(line)
                continue
            }

            val lineMatch = sdpLineRegex.matchEntire(line) ?: continue
            val type = lineMatch.groupValues[1]
            val value = lineMatch.groupValues[2]

            if (type == "a") {
                if (validAttributeValueRegex.matches(value) && isAllowedControlAttribute(value, lanPolicy)) {
                    out.add("a=$value")
                }
            } else {
                out.add("$type=$value")
            }
        }

        if (out.isEmpty()) return ""
        return out.joinToString(separator = "\r\n", postfix = "\r\n")
    }

    private fun isAllowedControlAttribute(attributeValue: String, lanPolicy: LanPolicy): Boolean {
        val colonIndex = attributeValue.indexOf(':')
        if (colonIndex <= 0) return true
        val attrName = attributeValue.substring(0, colonIndex)
        if (!attrName.equals("control", ignoreCase = true)) return true
        val target = attributeValue.substring(colonIndex + 1).trim()
        if (target.startsWith("rtsp://", ignoreCase = true) ||
            target.startsWith("rtsps://", ignoreCase = true)
        ) {
            return LocalSubnetValidator.validateLanRtspUri(target, lanPolicy).isSuccess
        }
        return true
    }

    /**
     * Inspects a complete RTSP response (headers + body). If it carries `Content-Type: application/sdp`,
     * sanitizes the SDP body and updates `Content-Length`. Otherwise returns null (no rewrite needed).
     */
    fun rewriteRtspSdpResponse(
        headersBytes: ByteArray,
        bodyBytes: ByteArray,
        lanPolicy: LanPolicy = LanPolicy()
    ): ByteArray? {
        val headersText = String(headersBytes, StandardCharsets.UTF_8)
        if (!contentTypeSdpRegex.containsMatchIn(headersText)) {
            return null
        }

        val rawSdp = String(bodyBytes, StandardCharsets.UTF_8)
        val sanitizedSdp = sanitize(rawSdp, lanPolicy)
        val sanitizedBodyBytes = sanitizedSdp.toByteArray(StandardCharsets.UTF_8)

        val updatedHeadersText = if (contentLengthHeaderRegex.containsMatchIn(headersText)) {
            contentLengthHeaderRegex.replace(headersText) {
                "Content-Length: ${sanitizedBodyBytes.size}"
            }
        } else {
            val trimmed = headersText.removeSuffix("\r\n\r\n").removeSuffix("\r\n")
            "$trimmed\r\nContent-Length: ${sanitizedBodyBytes.size}\r\n\r\n"
        }

        val normalizedHeaders = if (updatedHeadersText.endsWith("\r\n\r\n")) {
            updatedHeadersText
        } else {
            updatedHeadersText.trimEnd('\r', '\n') + "\r\n\r\n"
        }
        val headerOut = normalizedHeaders.toByteArray(StandardCharsets.UTF_8)
        return ByteArray(headerOut.size + sanitizedBodyBytes.size).also { combined ->
            System.arraycopy(headerOut, 0, combined, 0, headerOut.size)
            System.arraycopy(sanitizedBodyBytes, 0, combined, headerOut.size, sanitizedBodyBytes.size)
        }
    }

    internal fun findHeaderEndIndex(buffer: ByteArray, length: Int): Int {
        if (length < headerTerminator.size) return -1
        for (i in 0..length - headerTerminator.size) {
            if (buffer[i] == headerTerminator[0] &&
                buffer[i + 1] == headerTerminator[1] &&
                buffer[i + 2] == headerTerminator[2] &&
                buffer[i + 3] == headerTerminator[3]
            ) {
                return i + headerTerminator.size
            }
        }
        return -1
    }

    internal fun parseContentLength(headersText: String): Int {
        val match = contentLengthHeaderRegex.find(headersText) ?: return 0
        return match.groupValues[1].toIntOrNull()?.coerceAtLeast(0) ?: 0
    }

    internal fun containsSdpContentType(headersText: String): Boolean =
        contentTypeSdpRegex.containsMatchIn(headersText)

    private fun shouldSkipMediaSection(mediaValue: String): Boolean {
        val match = mediaDescriptionRegex.matchEntire(mediaValue) ?: return true
        val mediaType = match.groupValues[1].lowercase()
        val portToken = match.groupValues[2]
        if (mediaType.startsWith("application/tp-link") || mediaType == "application") {
            return true
        }
        val port = portToken.substringBefore('/').toIntOrNull() ?: return true
        if (port < 0) return true
        return mediaType != "video" && mediaType != "audio"
    }
}

/**
 * SocketFactory wrapper that enforces E1 LAN-only outbound socket targets via [LocalSubnetValidator]
 * and hooks into Media3's RtspMediaSource TCP socket to sanitize Tapo `DESCRIBE` SDP bodies on
 * the fly while leaving all RTP/RTCP interleaved frames untouched.
 */
class TapoSdpSanitizingSocketFactory(
    private val delegate: SocketFactory = getDefault(),
    private val lanPolicy: LanPolicy = LanPolicy()
) : SocketFactory() {

    override fun createSocket(): Socket = SanitizingSocket(delegate.createSocket(), lanPolicy)

    override fun createSocket(host: String, port: Int): Socket {
        requireAllowedLanHost(host, lanPolicy)
        return SanitizingSocket(delegate.createSocket(host, port), lanPolicy)
    }

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int
    ): Socket {
        requireAllowedLanHost(host, lanPolicy)
        return SanitizingSocket(delegate.createSocket(host, port, localHost, localPort), lanPolicy)
    }

    override fun createSocket(host: InetAddress, port: Int): Socket {
        requireAllowedLanHost(host.hostAddress.orEmpty(), lanPolicy)
        return SanitizingSocket(delegate.createSocket(host, port), lanPolicy)
    }

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int
    ): Socket {
        requireAllowedLanHost(address.hostAddress.orEmpty(), lanPolicy)
        return SanitizingSocket(delegate.createSocket(address, port, localAddress, localPort), lanPolicy)
    }

    internal companion object {
        fun requireAllowedLanHost(host: String, lanPolicy: LanPolicy) {
            if (!LocalSubnetValidator.isAllowedLanHost(host, lanPolicy)) {
                throw IOException(
                    "Blocked non-LAN RTSP socket target: $host",
                    SecurityException("Target host $host is not an allowed LAN IPv4 literal")
                )
            }
        }

        fun requireAllowedSocketAddress(endpoint: SocketAddress, lanPolicy: LanPolicy) {
            val inet = endpoint as? InetSocketAddress
                ?: throw IOException(
                    "Blocked non-INET RTSP socket endpoint: $endpoint",
                    SecurityException("Unsupported socket endpoint type")
                )
            val targetHost = if (inet.isUnresolved) {
                inet.hostString
            } else {
                inet.address?.hostAddress ?: inet.hostString
            }
            requireAllowedLanHost(targetHost.orEmpty(), lanPolicy)
        }
    }

    private class SanitizingSocket(
        private val delegate: Socket,
        private val lanPolicy: LanPolicy
    ) : Socket() {
        @Volatile
        private var wrappedInputStream: InputStream? = null

        override fun connect(endpoint: SocketAddress) {
            requireAllowedSocketAddress(endpoint, lanPolicy)
            delegate.connect(endpoint)
        }

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            requireAllowedSocketAddress(endpoint, lanPolicy)
            delegate.connect(endpoint, timeout)
        }

        override fun bind(bindpoint: SocketAddress?) = delegate.bind(bindpoint)
        override fun getInetAddress(): InetAddress? = delegate.inetAddress
        override fun getLocalAddress(): InetAddress = delegate.localAddress
        override fun getPort(): Int = delegate.port
        override fun getLocalPort(): Int = delegate.localPort
        override fun getRemoteSocketAddress(): SocketAddress? = delegate.remoteSocketAddress
        override fun getLocalSocketAddress(): SocketAddress? = delegate.localSocketAddress
        override fun getOutputStream(): OutputStream = delegate.getOutputStream()
        override fun setTcpNoDelay(on: Boolean) { delegate.tcpNoDelay = on }
        override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay
        override fun setSoLinger(on: Boolean, linger: Int) = delegate.setSoLinger(on, linger)
        override fun getSoLinger(): Int = delegate.getSoLinger()
        override fun setSoTimeout(timeout: Int) { delegate.soTimeout = timeout }
        override fun getSoTimeout(): Int = delegate.soTimeout
        override fun setSendBufferSize(size: Int) { delegate.sendBufferSize = size }
        override fun getSendBufferSize(): Int = delegate.sendBufferSize
        override fun setReceiveBufferSize(size: Int) { delegate.receiveBufferSize = size }
        override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize
        override fun setKeepAlive(on: Boolean) { delegate.keepAlive = on }
        override fun getKeepAlive(): Boolean = delegate.keepAlive
        override fun isConnected(): Boolean = delegate.isConnected
        override fun isBound(): Boolean = delegate.isBound
        override fun isClosed(): Boolean = delegate.isClosed
        override fun close() = delegate.close()
        override fun shutdownInput() = delegate.shutdownInput()
        override fun shutdownOutput() = delegate.shutdownOutput()
        override fun isInputShutdown(): Boolean = delegate.isInputShutdown
        override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown

        override fun getInputStream(): InputStream {
            wrappedInputStream?.let { return it }
            val created = RtspSdpSanitizingInputStream(delegate.getInputStream(), lanPolicy)
            wrappedInputStream = created
            return created
        }
    }
}

/**
 * Buffers only RTSP text headers when an incoming message starts with `RTSP/` and rewrites the
 * SDP body iff `Content-Type: application/sdp` is present. Interleaved RTP frames (`$` = 0x24)
 * and non-SDP responses bypass buffering immediately.
 */
internal class RtspSdpSanitizingInputStream(
    input: InputStream,
    private val lanPolicy: LanPolicy = LanPolicy()
) : FilterInputStream(input) {

    private var pendingBytes: ByteArray? = null
    private var pendingOffset = 0

    override fun read(): Int {
        val single = ByteArray(1)
        val count = read(single, 0, 1)
        return if (count <= 0) -1 else (single[0].toInt() and 0xFF)
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0

        val buffered = pendingBytes
        if (buffered != null) {
            val available = buffered.size - pendingOffset
            val toCopy = minOf(len, available)
            System.arraycopy(buffered, pendingOffset, b, off, toCopy)
            pendingOffset += toCopy
            if (pendingOffset >= buffered.size) {
                pendingBytes = null
                pendingOffset = 0
            }
            return toCopy
        }

        val firstByte = `in`.read()
        if (firstByte == -1) return -1

        // Interleaved RTP/RTCP frame starts with '$' (0x24): pass straight through without parsing.
        if (firstByte != 'R'.code) {
            b[off] = firstByte.toByte()
            if (len > 1) {
                val avail = `in`.available()
                if (avail > 0) {
                    val extra = `in`.read(b, off + 1, minOf(len - 1, avail))
                    return if (extra > 0) 1 + extra else 1
                }
            }
            return 1
        }

        // Read until end of RTSP headers (`\r\n\r\n`) or non-RTSP mismatch.
        val headerOut = ByteArrayOutputStream(512)
        headerOut.write(firstByte)
        var state = 0 // tracks \r\n\r\n
        while (headerOut.size() < MAX_RTSP_HEADER_BYTES) {
            val next = `in`.read()
            if (next == -1) break
            headerOut.write(next)
            state = when {
                state == 0 && next == '\r'.code -> 1
                state == 1 && next == '\n'.code -> 2
                state == 2 && next == '\r'.code -> 3
                state == 3 && next == '\n'.code -> 4
                next == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }

        val headerBytes = headerOut.toByteArray()
        val headerText = String(headerBytes, StandardCharsets.UTF_8)
        val contentLength = if (headerText.startsWith("RTSP/")) {
            TapoSdpSanitizer.parseContentLength(headerText)
        } else {
            0
        }

        val finalPacket = if (
            contentLength in 1..MAX_SDP_BODY_BYTES &&
            TapoSdpSanitizer.containsSdpContentType(headerText)
        ) {
            val bodyBytes = ByteArray(contentLength)
            var totalRead = 0
            while (totalRead < contentLength) {
                val readCount = `in`.read(bodyBytes, totalRead, contentLength - totalRead)
                if (readCount == -1) break
                totalRead += readCount
            }
            if (totalRead == contentLength) {
                TapoSdpSanitizer.rewriteRtspSdpResponse(headerBytes, bodyBytes, lanPolicy)
                    ?: combine(headerBytes, bodyBytes, totalRead)
            } else {
                combine(headerBytes, bodyBytes, totalRead)
            }
        } else {
            headerBytes
        }

        val toCopy = minOf(len, finalPacket.size)
        System.arraycopy(finalPacket, 0, b, off, toCopy)
        if (toCopy < finalPacket.size) {
            pendingBytes = finalPacket
            pendingOffset = toCopy
        }
        return toCopy
    }

    private fun combine(headers: ByteArray, body: ByteArray, bodyLen: Int): ByteArray =
        ByteArray(headers.size + bodyLen).also { combined ->
            System.arraycopy(headers, 0, combined, 0, headers.size)
            System.arraycopy(body, 0, combined, headers.size, bodyLen)
        }

    companion object {
        private const val MAX_RTSP_HEADER_BYTES = 16 * 1024
        private const val MAX_SDP_BODY_BYTES = 256 * 1024
    }
}

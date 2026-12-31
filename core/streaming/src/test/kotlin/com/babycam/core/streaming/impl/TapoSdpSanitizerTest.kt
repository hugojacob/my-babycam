/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import com.babycam.core.model.security.LanPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.nio.charset.StandardCharsets
import javax.net.SocketFactory

class TapoSdpSanitizerTest {

    private fun loadFixture(name: String): String {
        val stream = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("fixtures/$name")
        ) { "Missing fixture: fixtures/$name" }
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    @Test
    fun `sanitize strips TP-Link application media section and malformed a lines while preserving video and audio`() {
        val rawSdp = loadFixture("tapo_c200_describe.sdp")

        val sanitized = TapoSdpSanitizer.sanitize(rawSdp)

        assertFalse(sanitized.contains("application/TP-Link", ignoreCase = true))
        assertFalse(sanitized.contains("m=application/TP-Link", ignoreCase = true))
        assertFalse(sanitized.contains("smart/1/90000"))
        assertFalse(sanitized.contains("x-tp-smart-info"))
        assertFalse(sanitized.contains("broken line with spaces"))
        assertFalse(sanitized.contains("malformed_without_colon_or_bad"))

        assertTrue(sanitized.contains("m=video 0 RTP/AVP 96"))
        assertTrue(sanitized.contains("a=rtpmap:96 H264/90000"))
        assertTrue(sanitized.contains("a=fmtp:96 packetization-mode=1;profile-level-id=4D002A;sprop-parameter-sets=Z00AKpWoFAFuQA==,aO48gA=="))
        assertTrue(sanitized.contains("m=audio 0 RTP/AVP 0"))
        assertTrue(sanitized.contains("a=rtpmap:0 PCMU/8000"))
        assertTrue(sanitized.contains("a=control:trackID=1"))
        assertTrue(sanitized.contains("a=control:trackID=2"))
    }

    @Test
    fun `sanitize preserves H265 PCMA and AAC tracks`() {
        val sdp = """
            v=0
            o=- 1 1 IN IP4 192.168.1.60
            s=Cam
            t=0 0
            a=bad attribute with spaces
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H265/90000
            a=control:trackID=0
            m=audio 0 RTP/AVP 8 97
            a=rtpmap:8 PCMA/8000
            a=rtpmap:97 mpeg4-generic/16000/1
            a=fmtp:97 streamtype=5;profile-level-id=1;mode=AAC-hbr;config=1408
            a=control:trackID=1
            m=application/TP-Link 0 RTP/AVP smart/1/90000
            a=rtpmap:100 smart/1/90000
        """.trimIndent()

        val sanitized = TapoSdpSanitizer.sanitize(sdp)

        assertTrue(sanitized.contains("H265/90000"))
        assertTrue(sanitized.contains("PCMA/8000"))
        assertTrue(sanitized.contains("mpeg4-generic/16000/1"))
        assertFalse(sanitized.contains("TP-Link"))
        assertFalse(sanitized.contains("bad attribute"))
    }

    @Test
    fun `sanitized Tapo SDP parses cleanly in Media3 SessionDescriptionParser`() {
        val rawSdp = loadFixture("tapo_c200_describe.sdp")
        val sanitized = TapoSdpSanitizer.sanitize(rawSdp)

        // SessionDescriptionParser is package-private in Media3 1.8.0; invoke reflectively to verify parser compatibility.
        val parserClass = Class.forName("androidx.media3.exoplayer.rtsp.SessionDescriptionParser")
        val parseMethod = parserClass.getDeclaredMethod("parse", String::class.java).apply {
            isAccessible = true
        }
        val sessionDescription = parseMethod.invoke(null, sanitized)
        assertNotNull(sessionDescription)
    }

    @Test
    fun `rtsp sanitizing input stream rewrites DESCRIBE SDP and passes interleaved RTP frames through`() {
        val rawSdp = loadFixture("tapo_c200_describe.sdp")
        val rawBody = rawSdp.toByteArray(StandardCharsets.UTF_8)
        val headers = (
            "RTSP/1.0 200 OK\r\n" +
                "CSeq: 2\r\n" +
                "Content-Type: application/sdp\r\n" +
                "Content-Length: ${rawBody.size}\r\n\r\n"
            ).toByteArray(StandardCharsets.UTF_8)

        val interleavedRtp = byteArrayOf('$'.code.toByte(), 0x00, 0x00, 0x04, 0x11, 0x22, 0x33, 0x44)
        val wireStream = ByteArrayInputStream(headers + rawBody + interleavedRtp)
        val sanitizingStream = RtspSdpSanitizingInputStream(wireStream)

        val outBytes = sanitizingStream.readBytes()
        val fullText = String(outBytes, 0, outBytes.size - interleavedRtp.size, StandardCharsets.UTF_8)

        assertFalse(fullText.contains("application/TP-Link", ignoreCase = true))
        assertFalse(fullText.contains("smart/1/90000"))
        assertTrue(fullText.contains("H264/90000"))
        assertTrue(fullText.contains("PCMU/8000"))

        val expectedBodyLen = TapoSdpSanitizer.sanitize(rawSdp).toByteArray(StandardCharsets.UTF_8).size
        assertTrue(fullText.contains("Content-Length: $expectedBodyLen\r\n"))

        val trailingRtp = outBytes.copyOfRange(outBytes.size - interleavedRtp.size, outBytes.size)
        assertArrayEquals(interleavedRtp, trailingRtp)
    }

    @Test
    fun `rewriteRtspSdpResponse returns null for non-SDP responses`() {
        val headers = "RTSP/1.0 200 OK\r\nCSeq: 1\r\nPublic: DESCRIBE, SETUP, PLAY\r\n\r\n"
            .toByteArray(StandardCharsets.UTF_8)
        assertNull(TapoSdpSanitizer.rewriteRtspSdpResponse(headers, ByteArray(0)))
    }

    @Test
    fun `sanitize returns empty string for blank input`() {
        assertEquals("", TapoSdpSanitizer.sanitize("   \r\n  "))
    }

    @Test
    fun `sanitize strips off-LAN control URLs while keeping LAN and relative control lines`() {
        val sdp = """
            v=0
            o=- 1 1 IN IP4 192.168.1.50
            s=Tapo
            t=0 0
            a=control:*
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:rtsp://8.8.8.8:554/trackID=1
            a=control:rtsps://evil.example.com:322/trackID=1
            a=control:rtsp://192.168.1.50:554/trackID=1
            m=audio 0 RTP/AVP 0
            a=rtpmap:0 PCMU/8000
            a=control:trackID=2
        """.trimIndent()

        val sanitized = TapoSdpSanitizer.sanitize(sdp)

        assertFalse(sanitized.contains("8.8.8.8"))
        assertFalse(sanitized.contains("evil.example.com"))
        assertTrue(sanitized.contains("a=control:*"))
        assertTrue(sanitized.contains("a=control:rtsp://192.168.1.50:554/trackID=1"))
        assertTrue(sanitized.contains("a=control:trackID=2"))
    }

    @Test
    fun `TapoSdpSanitizingSocketFactory rejects non-LAN targets via LocalSubnetValidator`() {
        var delegatedCalls = 0
        val recordingDelegate = object : SocketFactory() {
            override fun createSocket(): Socket {
                delegatedCalls++
                return object : Socket() {
                    override fun connect(endpoint: SocketAddress) {
                        delegatedCalls++
                    }

                    override fun connect(endpoint: SocketAddress, timeout: Int) {
                        delegatedCalls++
                    }
                }
            }

            override fun createSocket(host: String, port: Int): Socket {
                delegatedCalls++
                return Socket()
            }

            override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket {
                delegatedCalls++
                return Socket()
            }

            override fun createSocket(host: InetAddress, port: Int): Socket {
                delegatedCalls++
                return Socket()
            }

            override fun createSocket(
                address: InetAddress,
                port: Int,
                localAddress: InetAddress,
                localPort: Int
            ): Socket {
                delegatedCalls++
                return Socket()
            }
        }

        val factory = TapoSdpSanitizingSocketFactory(delegate = recordingDelegate)

        assertThrows(IOException::class.java) { factory.createSocket("8.8.8.8", 554) }
        assertThrows(IOException::class.java) { factory.createSocket("evil.example.com", 554) }
        assertThrows(IOException::class.java) { factory.createSocket("127.0.0.1", 554) }
        assertThrows(IOException::class.java) {
            factory.createSocket(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)), 554)
        }
        assertEquals(0, delegatedCalls)

        // Unconnected socket must also reject off-LAN connect(SocketAddress):
        val unconnected = factory.createSocket()
        assertEquals(1, delegatedCalls)
        assertThrows(IOException::class.java) {
            unconnected.connect(InetSocketAddress.createUnresolved("evil.example.com", 554), 1000)
        }
        assertThrows(IOException::class.java) {
            unconnected.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)), 554))
        }
        assertEquals(1, delegatedCalls)

        // Allowed RFC 1918 LAN target delegates cleanly:
        factory.createSocket("192.168.1.50", 554)
        assertEquals(2, delegatedCalls)

        // Loopback allowed only when LanPolicy permits it for testing:
        val testFactory = TapoSdpSanitizingSocketFactory(
            delegate = recordingDelegate,
            lanPolicy = LanPolicy(allowLoopbackForTesting = true)
        )
        testFactory.createSocket("127.0.0.1", 8554)
        assertEquals(3, delegatedCalls)
    }
}

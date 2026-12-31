/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class OnvifDiscoveryClientTest {

    private class FakeMulticastSocket(
        private val responsesBySendCount: (Int) -> List<ByteArray>,
        private val blockOnReceiveWhenEmpty: Boolean = false
    ) : MulticastSocket(0) {
        val sentPayloads = CopyOnWriteArrayList<String>()
        val sentPorts = CopyOnWriteArrayList<Int>()
        var configuredBufferSize: Int = 0
        var wasClosed = AtomicBoolean(false)
        val receiveBlockedLatch = CountDownLatch(1)
        private val sendCounter = AtomicInteger(0)
        private val pendingResponses = ArrayDeque<ByteArray>()

        override fun getReceiveBufferSize(): Int = configuredBufferSize

        override fun setReceiveBufferSize(size: Int) {
            configuredBufferSize = size
        }

        override fun send(p: DatagramPacket) {
            val xml = p.data.copyOfRange(p.offset, p.offset + p.length).toString(Charsets.UTF_8)
            sentPayloads.add(xml)
            sentPorts.add(p.port)
            val count = sendCounter.incrementAndGet()
            responsesBySendCount(count).forEach { pendingResponses.addLast(it) }
        }

        override fun receive(p: DatagramPacket) {
            if (isClosed) throw java.net.SocketException("Socket closed")
            if (pendingResponses.isNotEmpty()) {
                val bytes = pendingResponses.removeFirst()
                System.arraycopy(bytes, 0, p.data, p.offset, bytes.size)
                p.length = bytes.size
                p.address = InetAddress.getByName("192.168.1.50")
                p.port = 3702
                return
            }
            if (blockOnReceiveWhenEmpty) {
                receiveBlockedLatch.countDown()
                while (!isClosed) {
                    Thread.sleep(20)
                }
                throw java.net.SocketException("Socket closed")
            }
            throw SocketTimeoutException("No packets")
        }

        override fun close() {
            wasClosed.set(true)
            super.close()
        }
    }

    @Test
    fun `discovers Tapo camera sends typed and untyped probes retries with fresh MessageID and deduplicates`() = runTest {
        val probeMatchXml = TestFixtures.load("tapo_ws_discovery_probe_match.xml").toByteArray(Charsets.UTF_8)
        val nonLanProbeMatch = """
            <?xml version="1.0" encoding="UTF-8"?>
            <e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"
                        xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"
                        xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery">
              <e:Body>
                <d:ProbeMatches>
                  <d:ProbeMatch>
                    <w:EndpointReference><w:Address>urn:uuid:evil-wan</w:Address></w:EndpointReference>
                    <d:XAddrs>http://8.8.8.8:2020/onvif/device_service http://evil.com:2020/onvif/device_service</d:XAddrs>
                  </d:ProbeMatch>
                </d:ProbeMatches>
              </e:Body>
            </e:Envelope>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val fakeSocket = FakeMulticastSocket(
            responsesBySendCount = { sendCount ->
                when (sendCount) {
                    1 -> listOf(probeMatchXml, nonLanProbeMatch)
                    2 -> listOf(probeMatchXml) // duplicate response to untyped probe
                    3 -> listOf(probeMatchXml) // duplicate response on t=1.2s retry
                    else -> emptyList()
                }
            }
        )

        val lockAcquired = AtomicBoolean(false)
        val lockReleased = AtomicBoolean(false)
        var capturedLocalAddr: Inet4Address? = null
        val nanoClock = AtomicLong(0L)

        val fakeGuard = object : MulticastGuard {
            override suspend fun <T> withMulticastLock(
                tag: String,
                block: suspend (WifiNetworkBinding?) -> T
            ): T {
                lockAcquired.set(true)
                try {
                    val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
                    val nic = NetworkInterface.getByInetAddress(loopback)
                    val binding = WifiNetworkBinding(
                        networkInterface = nic,
                        localIpv4Address = loopback,
                        socketBinder = {}
                    )
                    return block(binding)
                } finally {
                    lockReleased.set(true)
                }
            }
        }

        val client = OnvifDiscoveryClient(
            multicastGuard = fakeGuard,
            pullParserProvider = kxmlPullParserProvider(),
            socketFactory = { addr ->
                capturedLocalAddr = addr
                fakeSocket
            },
            retryDelayMs = 50L,
            nanoTimeProvider = {
                // Advance 30ms per poll so retry at 50ms and deadline at 150ms both trigger quickly
                nanoClock.addAndGet(30_000_000L)
            }
        )

        val cameras = client.discover(timeoutMs = 150L)

        assertTrue(lockAcquired.get())
        assertTrue(lockReleased.get())
        assertTrue(fakeSocket.wasClosed.get())
        assertEquals("127.0.0.1", capturedLocalAddr?.hostAddress)
        assertTrue(fakeSocket.configuredBufferSize >= 16 * 1024)
        assertEquals(65_507, fakeSocket.configuredBufferSize)

        // 2 initial probes (typed + untyped) + 2 retry probes (typed + untyped) = 4 sent packets
        assertEquals(4, fakeSocket.sentPayloads.size)
        assertTrue(fakeSocket.sentPorts.all { it == 3702 })

        // Verify typed & untyped probes + mustUnderstand="true" + distinct MessageIDs + no leading whitespace before <?xml
        assertTrue(fakeSocket.sentPayloads.all { it.startsWith("""<?xml version="1.0" encoding="UTF-8"?>""") })
        assertTrue(fakeSocket.sentPayloads[0].contains("<d:Types>dn:NetworkVideoTransmitter</d:Types>"))
        assertTrue(fakeSocket.sentPayloads[1].contains("<d:Probe/>"))
        assertTrue(fakeSocket.sentPayloads.all { it.contains("""e:mustUnderstand="true"""") })
        assertTrue(fakeSocket.sentPayloads.all { it.contains("urn:schemas-xmlsoap-org:ws:2005:04:discovery") })

        val msgIds = fakeSocket.sentPayloads.map { xml ->
            Regex("""<w:MessageID>(.*?)</w:MessageID>""").find(xml)?.groupValues?.get(1)
        }
        assertEquals(4, msgIds.distinct().size)

        // Only the valid LAN IPv4 device is returned, deduplicated to 1 entry
        assertEquals(1, cameras.size)
        val cam = cameras.single()
        assertEquals("urn:uuid:3fa85f64-5717-4562-b3fc-2c963f66afa6", cam.endpointUuid)
        assertEquals("192.168.1.50", cam.host)
        assertEquals(2020, cam.onvifPort)
        assertEquals("http://192.168.1.50:2020/onvif/device_service", cam.deviceServiceUrl)
        assertEquals("Tapo Nursery C200", cam.nameHint)
    }

    @Test
    fun `binds real MulticastSocket to ephemeral port 0 never 3702`() = runTest {
        val fakeGuard = object : MulticastGuard {
            override suspend fun <T> withMulticastLock(
                tag: String,
                block: suspend (WifiNetworkBinding?) -> T
            ): T = block(null)
        }

        var boundLocalPort = -1
        val client = OnvifDiscoveryClient(
            multicastGuard = fakeGuard,
            pullParserProvider = kxmlPullParserProvider(),
            socketFactory = {
                object : MulticastSocket(0) {
                    init {
                        boundLocalPort = localPort
                    }
                    override fun send(p: DatagramPacket) {}
                    override fun receive(p: DatagramPacket) {
                        throw SocketTimeoutException("done")
                    }
                }
            },
            retryDelayMs = 1_200L,
            nanoTimeProvider = object : () -> Long {
                var t = 0L
                override fun invoke(): Long {
                    t += 50_000_000L
                    return t
                }
            }
        )

        val result = client.discover(timeoutMs = 60L)
        assertTrue(result.isEmpty())
        assertTrue(boundLocalPort > 0)
        assertFalse(boundLocalPort == 3702)
    }

    @Test
    fun `releases MulticastLock and closes socket on CancellationException`() = runTest {
        val lockReleased = AtomicBoolean(false)
        val fakeSocket = FakeMulticastSocket(
            responsesBySendCount = { emptyList() },
            blockOnReceiveWhenEmpty = true
        )
        val fakeGuard = object : MulticastGuard {
            override suspend fun <T> withMulticastLock(
                tag: String,
                block: suspend (WifiNetworkBinding?) -> T
            ): T {
                try {
                    return block(null)
                } finally {
                    lockReleased.set(true)
                }
            }
        }
        val client = OnvifDiscoveryClient(
            multicastGuard = fakeGuard,
            pullParserProvider = kxmlPullParserProvider(),
            socketFactory = { fakeSocket },
            retryDelayMs = 1_200L,
            nanoTimeProvider = System::nanoTime
        )

        val job = async(Dispatchers.Default) {
            client.discover(timeoutMs = 10_000L)
        }
        assertTrue(fakeSocket.receiveBlockedLatch.await(3, TimeUnit.SECONDS))
        job.cancel()
        val outcome = runCatching { job.await() }

        assertTrue(outcome.exceptionOrNull() is CancellationException)
        assertTrue(lockReleased.get())
        assertTrue(fakeSocket.wasClosed.get())
    }
}

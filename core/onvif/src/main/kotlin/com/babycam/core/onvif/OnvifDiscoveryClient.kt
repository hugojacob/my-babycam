/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LocalSubnetValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.UUID

class OnvifDiscoveryClient internal constructor(
    private val multicastGuard: MulticastGuard,
    private val pullParserProvider: PullParserProvider,
    private val lanPolicy: LanPolicy = LanPolicy(),
    private val socketFactory: (Inet4Address?) -> MulticastSocket,
    private val retryDelayMs: Long,
    private val nanoTimeProvider: () -> Long
) {
    constructor(
        multicastGuard: MulticastGuard,
        pullParserProvider: PullParserProvider,
        lanPolicy: LanPolicy = LanPolicy()
    ) : this(
        multicastGuard = multicastGuard,
        pullParserProvider = pullParserProvider,
        lanPolicy = lanPolicy,
        socketFactory = { localAddr ->
            if (localAddr != null) {
                MulticastSocket(InetSocketAddress(localAddr, 0))
            } else {
                MulticastSocket(0)
            }
        },
        retryDelayMs = DEFAULT_RETRY_DELAY_MS,
        nanoTimeProvider = System::nanoTime
    )

    suspend fun discover(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        multicastGroup: String = DEFAULT_MULTICAST_GROUP,
        multicastPort: Int = DEFAULT_MULTICAST_PORT
    ): List<DiscoveredCamera> {
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        require(multicastPort in 1..65535) { "multicastPort out of range: $multicastPort" }

        return multicastGuard.withMulticastLock("BabyCam:OnvifDiscovery") { binding ->
            coroutineScope {
                val socket = socketFactory(binding?.localIpv4Address)
                val closeOnCancelJob = launch(
                    context = Dispatchers.Unconfined,
                    start = CoroutineStart.UNDISPATCHED
                ) {
                    try {
                        awaitCancellation()
                    } finally {
                        runCatching { socket.close() }
                    }
                }

                withContext(Dispatchers.IO) {
                    val targetAddress = InetAddress.getByName(multicastGroup)
                    try {
                    if (binding != null) {
                        binding.socketBinder(socket)
                        runCatching { socket.networkInterface = binding.networkInterface }
                    }
                    if (socket.receiveBufferSize < RECEIVE_BUFFER_BYTES) {
                        socket.receiveBufferSize = RECEIVE_BUFFER_BYTES
                    }
                    socket.soTimeout = SOCKET_POLL_TIMEOUT_MS

                    sendProbePair(socket, targetAddress, multicastPort)

                    val startNs = nanoTimeProvider()
                    val deadlineNs = startNs + timeoutMs * 1_000_000L
                    val retryNs = startNs + retryDelayMs * 1_000_000L
                    var retried = false

                    val seenByUuid = linkedMapOf<String, DiscoveredCamera>()
                    val seenHostPorts = hashSetOf<String>()
                    val receiveBuf = ByteArray(RECEIVE_BUFFER_BYTES)

                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val nowNs = nanoTimeProvider()
                        if (nowNs >= deadlineNs) break

                        if (!retried && nowNs >= retryNs) {
                            retried = true
                            sendProbePair(socket, targetAddress, multicastPort)
                        }

                        val remainingMs = ((deadlineNs - nowNs) / 1_000_000L).coerceAtLeast(1L)
                        socket.soTimeout = remainingMs.coerceAtMost(SOCKET_POLL_TIMEOUT_MS.toLong()).toInt()

                        val packet = DatagramPacket(receiveBuf, receiveBuf.size)
                        try {
                            socket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            continue
                        } catch (e: SocketException) {
                            currentCoroutineContext().ensureActive()
                            if (socket.isClosed) break
                            throw e
                        }

                        val payload = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                        val parsedMatches = runCatching {
                            val xml = XmlHardening.validateXmlBytes(payload)
                            SoapParser.parseProbeMatches(pullParserProvider, xml)
                        }.getOrNull().orEmpty()

                        for (match in parsedMatches) {
                            val validUrl = match.xAddrs
                                .firstOrNull { LocalSubnetValidator.validateLanHttpUrl(it, lanPolicy).isSuccess }
                                ?: continue

                            val uri = runCatching { URI(validUrl) }.getOrNull() ?: continue
                            val host = uri.host ?: continue
                            val port = when {
                                uri.port in 1..65535 -> uri.port
                                uri.scheme.equals("https", ignoreCase = true) -> 443
                                else -> 80
                            }
                            val uuid = match.endpointAddress?.takeIf { it.isNotBlank() } ?: "$host:$port"
                            val hostPortKey = "$host:$port"

                            val existing = seenByUuid[uuid]
                            if (existing != null || hostPortKey in seenHostPorts) {
                                continue
                            }

                            val camera = DiscoveredCamera(
                                endpointUuid = uuid,
                                host = host,
                                onvifPort = port,
                                deviceServiceUrl = validUrl,
                                nameHint = extractNameHint(match.scopes),
                                scopes = match.scopes
                            )
                            seenByUuid[uuid] = camera
                            seenHostPorts.add(hostPortKey)
                        }
                    }

                    seenByUuid.values.toList()
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    closeOnCancelJob.cancel()
                    runCatching { socket.close() }
                }
                }
            }
        }
    }

    private fun sendProbePair(
        socket: MulticastSocket,
        targetAddress: InetAddress,
        multicastPort: Int
    ) {
        val typedProbe = buildProbeXml(
            messageId = "uuid:${UUID.randomUUID()}",
            typed = true
        ).toByteArray(Charsets.UTF_8)
        val untypedProbe = buildProbeXml(
            messageId = "uuid:${UUID.randomUUID()}",
            typed = false
        ).toByteArray(Charsets.UTF_8)

        socket.send(DatagramPacket(typedProbe, typedProbe.size, targetAddress, multicastPort))
        socket.send(DatagramPacket(untypedProbe, untypedProbe.size, targetAddress, multicastPort))
    }

    internal fun buildProbeXml(messageId: String, typed: Boolean): String {
        val body = if (typed) {
            "<d:Probe>\n  <d:Types>dn:NetworkVideoTransmitter</d:Types>\n</d:Probe>"
        } else {
            "<d:Probe/>"
        }
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"""")
            appendLine("""            xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"""")
            appendLine("""            xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"""")
            appendLine("""            xmlns:dn="http://www.onvif.org/ver10/network/wsdl">""")
            appendLine("  <e:Header>")
            appendLine("    <w:MessageID>${XmlHardening.escapeXml(messageId)}</w:MessageID>")
            appendLine("""    <w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>""")
            appendLine("""    <w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>""")
            appendLine("  </e:Header>")
            appendLine("  <e:Body>")
            appendLine(body.prependIndent("    "))
            appendLine("  </e:Body>")
            append("</e:Envelope>")
        }
    }

    private fun extractNameHint(scopes: List<String>): String? {
        val nameScope = scopes.firstOrNull { it.startsWith("onvif://www.onvif.org/name/", ignoreCase = true) }
            ?: return null
        val raw = nameScope.substringAfter("onvif://www.onvif.org/name/").trim()
        if (raw.isEmpty()) return null
        return runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(raw).takeIf { it.isNotBlank() }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3_500L
        const val DEFAULT_RETRY_DELAY_MS = 1_200L
        const val DEFAULT_MULTICAST_GROUP = "239.255.255.250"
        const val DEFAULT_MULTICAST_PORT = 3702
        const val RECEIVE_BUFFER_BYTES = 65_507
        private const val SOCKET_POLL_TIMEOUT_MS = 200
    }
}

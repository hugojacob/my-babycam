/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import org.xmlpull.v1.XmlPullParser
import java.net.Inet4Address
import java.net.MulticastSocket
import java.net.NetworkInterface

fun interface PullParserProvider {
    fun newPullParser(): XmlPullParser
}

data class WifiNetworkBinding(
    val networkInterface: NetworkInterface,
    val localIpv4Address: Inet4Address,
    val socketBinder: (MulticastSocket) -> Unit
)

interface MulticastGuard {
    suspend fun <T> withMulticastLock(tag: String, block: suspend (WifiNetworkBinding?) -> T): T
}

sealed interface PullPointHealth {
    data class Connected(val lastPollElapsedMs: Long) : PullPointHealth
    data class Reconnecting(val attempt: Int, val reason: String) : PullPointHealth
    data class Unsupported(val reason: String) : PullPointHealth
    data class AuthOrClockError(val reason: String) : PullPointHealth
    data object Paused : PullPointHealth
}

data class DiscoveredCamera(
    val endpointUuid: String,
    val host: String,
    val onvifPort: Int,
    val deviceServiceUrl: String,
    val nameHint: String?,
    val scopes: List<String>
)

data class OnvifProbeResult(
    val clockOffsetMs: Long,
    val mainStreamUri: String?,
    val subStreamUri: String?,
    val mainProfileToken: String?,
    val subProfileToken: String?,
    val ptzSupported: Boolean,
    val ptzProfileToken: String?,
    val ptzTimeoutSupported: Boolean,
    val ptzPanMin: Float,
    val ptzPanMax: Float,
    val ptzTiltMin: Float,
    val ptzTiltMax: Float,
    val onvifMotionSupported: Boolean
)

class OnvifXmlSecurityException(message: String) : SecurityException(message)

class OnvifSoapFaultException(
    val httpStatus: Int,
    val code: String?,
    val subcode: String?,
    val reason: String?
) : Exception(
    "ONVIF SOAP Fault (HTTP $httpStatus, code=$code, subcode=$subcode, reason=$reason)"
)

class OnvifAuthException(message: String, cause: Throwable? = null) : Exception(message, cause)

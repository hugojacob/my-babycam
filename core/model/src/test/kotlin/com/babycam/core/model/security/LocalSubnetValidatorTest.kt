/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocalSubnetValidatorTest {

    @Test
    fun `accepts RFC 1918 private IPv4 literals including emulator alias`() {
        assertTrue(LocalSubnetValidator.isAllowedLanHost("10.0.2.2"))
        assertTrue(LocalSubnetValidator.isAllowedLanHost("10.0.0.1"))
        assertTrue(LocalSubnetValidator.isAllowedLanHost("10.255.255.254"))
        assertTrue(LocalSubnetValidator.isAllowedLanHost("172.16.0.1"))
        assertTrue(LocalSubnetValidator.isAllowedLanHost("172.31.255.254"))
        assertTrue(LocalSubnetValidator.isAllowedLanHost("192.168.0.1"))
        assertTrue(LocalSubnetValidator.isAllowedLanHost("192.168.1.50"))
    }

    @Test
    fun `rejects DNS hostnames public IPs IPv6 and malformed literals`() {
        // DNS hostnames (DNS-rebinding SSRF protection)
        assertFalse(LocalSubnetValidator.isAllowedLanHost("camera.local"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("evil.com"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("localhost"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("192.168.1.50.nip.io"))

        // Public WAN & non-private ranges
        assertFalse(LocalSubnetValidator.isAllowedLanHost("8.8.8.8"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("172.15.255.255"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("172.32.0.1"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("192.167.1.1"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("0.0.0.0"))

        // IPv6 literals
        assertFalse(LocalSubnetValidator.isAllowedLanHost("::1"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("fe80::1"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("[::1]"))

        // Malformed / leading-zero / out-of-range
        assertFalse(LocalSubnetValidator.isAllowedLanHost(""))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("010.0.0.1"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("192.168.1.256"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("192.168.1"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("192.168.1.1.1"))
    }

    @Test
    fun `loopback and link-local obey LanPolicy flags`() {
        assertFalse(LocalSubnetValidator.isAllowedLanHost("127.0.0.1"))
        assertFalse(LocalSubnetValidator.isAllowedLanHost("127.0.1.1"))
        assertTrue(
            LocalSubnetValidator.isAllowedLanHost(
                "127.0.0.1",
                LanPolicy(allowLoopbackForTesting = true)
            )
        )

        assertFalse(LocalSubnetValidator.isAllowedLanHost("169.254.1.1"))
        assertTrue(
            LocalSubnetValidator.isAllowedLanHost(
                "169.254.1.1",
                LanPolicy(allowLinkLocalIfWifiIsLinkLocal = true)
            )
        )
    }

    @Test
    fun `validateLanHttpUrl and validateLanRtspUri validate schemes hosts and ports`() {
        assertTrue(LocalSubnetValidator.validateLanHttpUrl("http://192.168.1.50:2020/onvif/device_service").isSuccess)
        assertTrue(LocalSubnetValidator.validateLanHttpUrl("https://10.0.2.2:8443/onvif/event_service").isSuccess)
        assertTrue(LocalSubnetValidator.validateLanHttpUrl("rtsp://192.168.1.50:554/stream1").isFailure)
        assertTrue(LocalSubnetValidator.validateLanHttpUrl("http://evil.com/onvif").isFailure)
        assertTrue(LocalSubnetValidator.validateLanHttpUrl("http://127.0.0.1:8080/onvif").isFailure)
        assertTrue(
            LocalSubnetValidator.validateLanHttpUrl(
                "http://127.0.0.1:8080/onvif",
                LanPolicy(allowLoopbackForTesting = true)
            ).isSuccess
        )

        assertTrue(LocalSubnetValidator.validateLanRtspUri("rtsp://192.168.1.50:554/stream1").isSuccess)
        assertTrue(LocalSubnetValidator.validateLanRtspUri("rtsps://admin:pass@172.16.5.4:554/stream2").isSuccess)
        assertTrue(LocalSubnetValidator.validateLanRtspUri("http://192.168.1.50:554/stream1").isFailure)
        assertTrue(LocalSubnetValidator.validateLanRtspUri("rtsp://camera.local:554/stream1").isFailure)
        assertTrue(LocalSubnetValidator.validateLanRtspUri("rtsp://[::1]:554/stream1").isFailure)
    }

    @Test
    fun `normalizeSubscriptionTransportUrl rewrites host and port preserving path and query`() {
        val result = LocalSubnetValidator.normalizeSubscriptionTransportUrl(
            subAddress = "http://127.0.0.1:80/onvif/event_service?Idx=0&token=abc",
            cameraHost = "192.168.1.50",
            cameraPort = 2020
        )
        assertTrue(result.isSuccess)
        assertEquals(
            "http://192.168.1.50:2020/onvif/event_service?Idx=0&token=abc",
            result.getOrNull()
        )

        val httpsRoot = LocalSubnetValidator.normalizeSubscriptionTransportUrl(
            subAddress = "https://0.0.0.0",
            cameraHost = "10.0.2.2",
            cameraPort = 8000
        )
        assertEquals("https://10.0.2.2:8000/", httpsRoot.getOrNull())

        assertTrue(
            LocalSubnetValidator.normalizeSubscriptionTransportUrl(
                subAddress = "http://127.0.0.1/onvif/events",
                cameraHost = "evil.com",
                cameraPort = 2020
            ).isFailure
        )
        assertTrue(
            LocalSubnetValidator.normalizeSubscriptionTransportUrl(
                subAddress = "http://127.0.0.1/onvif/events",
                cameraHost = "192.168.1.50",
                cameraPort = 70000
            ).isFailure
        )
        assertTrue(
            LocalSubnetValidator.normalizeSubscriptionTransportUrl(
                subAddress = "http://user:pass@127.0.0.1/onvif/events",
                cameraHost = "192.168.1.50",
                cameraPort = 2020
            ).isFailure
        )
    }
}

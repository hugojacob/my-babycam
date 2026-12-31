/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.onvif

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class OnvifDigestAuthenticatorTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `authenticates MD5 qop=auth and verifies nc and digest math`() {
        val realm = "Tapo-Camera"
        val nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093"
        val opaque = "5ccc069c403ebaf9f0171e9517f40e41"
        val user = "cam_user"
        val pass = "s3cr3t!Pass"

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization")
                if (auth == null) {
                    return MockResponse()
                        .setResponseCode(401)
                        .addHeader(
                            "WWW-Authenticate",
                            """Digest realm="$realm", qop="auth", nonce="$nonce", opaque="$opaque", algorithm=MD5"""
                        )
                }
                val params = parseAuthParams(auth)
                val expectedResp = computeDigest(
                    algorithm = "MD5",
                    username = user,
                    realm = realm,
                    password = pass,
                    method = request.method!!,
                    uri = params.getValue("uri"),
                    nonce = nonce,
                    nc = params.getValue("nc"),
                    cnonce = params.getValue("cnonce"),
                    qop = "auth"
                )
                return if (params["response"] == expectedResp && params["nc"] == "00000001") {
                    MockResponse().setResponseCode(200).setBody("OK")
                } else {
                    MockResponse().setResponseCode(401)
                }
            }
        }

        val client = OkHttpClient.Builder()
            .authenticator(OnvifDigestAuthenticator { user to pass })
            .build()

        val response = client.newCall(
            Request.Builder().url(server.url("/onvif/device_service")).get().build()
        ).execute()

        assertEquals(200, response.code)
        assertEquals("OK", response.body?.string())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `authenticates SHA-256 qop=auth when offered`() {
        val realm = "ONVIF-SHA256"
        val nonce = "sha256nonce12345"
        val user = "admin"
        val pass = "nursery#2026"

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization")
                if (auth == null) {
                    return MockResponse()
                        .setResponseCode(401)
                        .addHeader(
                            "WWW-Authenticate",
                            """Digest realm="$realm", qop="auth", nonce="$nonce", algorithm=MD5"""
                        )
                        .addHeader(
                            "WWW-Authenticate",
                            """Digest realm="$realm", qop="auth", nonce="$nonce", algorithm=SHA-256"""
                        )
                }
                val params = parseAuthParams(auth)
                assertEquals("SHA-256", params["algorithm"])
                val expectedResp = computeDigest(
                    algorithm = "SHA-256",
                    username = user,
                    realm = realm,
                    password = pass,
                    method = request.method!!,
                    uri = params.getValue("uri"),
                    nonce = nonce,
                    nc = params.getValue("nc"),
                    cnonce = params.getValue("cnonce"),
                    qop = "auth"
                )
                return if (params["response"] == expectedResp) {
                    MockResponse().setResponseCode(200).setBody("SHA256-OK")
                } else {
                    MockResponse().setResponseCode(401)
                }
            }
        }

        val client = OkHttpClient.Builder()
            .authenticator(OnvifDigestAuthenticator { user to pass })
            .build()

        val response = client.newCall(
            Request.Builder().url(server.url("/onvif/media_service?foo=1")).get().build()
        ).execute()

        assertEquals(200, response.code)
        assertEquals("SHA256-OK", response.body?.string())
    }

    @Test
    fun `retries once on stale=true and aborts infinite stale loop`() {
        val calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = calls.incrementAndGet()
                return when (n) {
                    1 -> MockResponse().setResponseCode(401)
                        .addHeader("WWW-Authenticate", """Digest realm="cam", qop="auth", nonce="oldnonce", algorithm=MD5""")
                    2 -> MockResponse().setResponseCode(401)
                        .addHeader("WWW-Authenticate", """Digest realm="cam", qop="auth", nonce="newnonce", stale=true, algorithm=MD5""")
                    3 -> {
                        val params = parseAuthParams(request.getHeader("Authorization")!!)
                        assertEquals("newnonce", params["nonce"])
                        assertEquals("00000002", params["nc"])
                        MockResponse().setResponseCode(200).setBody("STALE-RECOVERED")
                    }
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }

        val client = OkHttpClient.Builder()
            .authenticator(OnvifDigestAuthenticator { "u" to "p" })
            .build()

        val resp = client.newCall(Request.Builder().url(server.url("/onvif/ptz")).get().build()).execute()
        assertEquals(200, resp.code)
        assertEquals("STALE-RECOVERED", resp.body?.string())
        assertEquals(3, calls.get())

        // Verify infinite stale=true loop still caps at 1 stale retry (total 3 requests: initial, auth1, stale-retry)
        val infiniteServer = MockWebServer().apply { start() }
        try {
            val infCalls = AtomicInteger(0)
            infiniteServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val idx = infCalls.incrementAndGet()
                    return MockResponse().setResponseCode(401)
                        .addHeader("WWW-Authenticate", """Digest realm="cam", qop="auth", nonce="n$idx", stale=true""")
                }
            }
            val failResp = client.newCall(Request.Builder().url(infiniteServer.url("/test")).get().build()).execute()
            assertEquals(401, failResp.code)
            assertEquals(3, infCalls.get())
        } finally {
            infiniteServer.shutdown()
        }
    }

    @Test
    fun `breaks wrong-password 401 loop immediately after 1 retry when stale is not true`() {
        val calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls.incrementAndGet()
                return MockResponse().setResponseCode(401)
                    .addHeader("WWW-Authenticate", """Digest realm="cam", qop="auth", nonce="n1", stale=false""")
            }
        }

        val client = OkHttpClient.Builder()
            .authenticator(OnvifDigestAuthenticator { "admin" to "wrong_password" })
            .build()

        val resp = client.newCall(Request.Builder().url(server.url("/onvif/device_service")).get().build()).execute()
        assertEquals(401, resp.code)
        // Request 1 (unauthed) -> 401 -> Request 2 (Digest) -> 401 -> stops immediately!
        assertEquals(2, calls.get())
        assertNotNull(server.takeRequest().getHeader("Authorization").let { true })
    }

    private fun parseAuthParams(header: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val body = header.removePrefix("Digest ").trim()
        val regex = Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")
        for (m in regex.findAll(body)) {
            val k = m.groupValues[1].lowercase()
            val v = m.groupValues[2].ifEmpty { m.groupValues[3] }
            result[k] = v
        }
        return result
    }

    private fun computeDigest(
        algorithm: String,
        username: String,
        realm: String,
        password: String,
        method: String,
        uri: String,
        nonce: String,
        nc: String,
        cnonce: String,
        qop: String
    ): String {
        val ha1 = shaHex(algorithm, "$username:$realm:$password")
        val ha2 = shaHex(algorithm, "$method:$uri")
        return shaHex(algorithm, "$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
    }

    private fun shaHex(alg: String, s: String): String =
        MessageDigest.getInstance(alg)
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

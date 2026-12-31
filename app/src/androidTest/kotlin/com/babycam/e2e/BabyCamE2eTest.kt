/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.e2e

import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.TextureView
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.babycam.BabyCamApplication
import com.babycam.core.model.AlertTriggerEvent
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.StreamQualityMode
import com.babycam.core.model.TriggerType
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.onvif.MulticastGuard
import com.babycam.core.onvif.OnvifDiscoveryClient
import com.babycam.core.onvif.OnvifEventSubscriber
import com.babycam.core.onvif.OnvifMediaPtzClient
import com.babycam.core.onvif.PullPointHealth
import com.babycam.core.onvif.WifiNetworkBinding
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.core.streaming.impl.AudioFocusController
import com.babycam.core.streaming.impl.Media3StreamPlayerFactory
import com.babycam.core.streaming.impl.MediaCaptureManager
import com.babycam.core.streaming.impl.RtspStreamManager
import com.babycam.di.AndroidClockProvider
import com.babycam.di.AndroidMonotonicClock
import com.babycam.di.AndroidMulticastGuard
import com.babycam.di.AndroidXmlPullParserProvider
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-End instrumentation test suite verifying:
 * 1. Emulator-local UDP multicast WS-Discovery (`OnvifDiscoveryClient`)
 * 2. Real ONVIF Probe, PTZ (`ContinuousMove` / `Stop` / zero presets), and `PullPoint` motion
 *    against host `mock_onvif_server.py` (`10.0.2.2:8088`)
 * 3. Real 3-stream concurrent Media3 RTSP playback (`cam1_sd`, `cam1_hd`, `cam2_sd`), JPEG
 *    snapshot capture, and `FragmentedMp4Muxer` recording verified with `MediaExtractor` against
 *    host `mediamtx` + `ffmpeg` (`10.0.2.2:8554`).
 */
@RunWith(AndroidJUnit4::class)
class BabyCamE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val isHostRequired: Boolean
        get() = InstrumentationRegistry.getArguments()
            .getString("e2eHostRequired")
            ?.equals("true", ignoreCase = true) == true

    private val rtspPort: Int
        get() = InstrumentationRegistry.getArguments()
            .getString("babycamRtspPort")
            ?.toIntOrNull()
            ?: DEFAULT_RTSP_PORT

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(2_000L, TimeUnit.MILLISECONDS)
            .readTimeout(5_000L, TimeUnit.MILLISECONDS)
            .build()
    }

    @Test
    fun wsDiscovery_discoversInProcessResponderOnLocalMulticastPort() = runBlocking {
        val multicastGroup = InetAddress.getByName("239.255.255.250")
        val responderSocket = MulticastSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(0))
            soTimeout = 200
        }
        val responderPort = responderSocket.localPort
        val multicastGuard = AndroidMulticastGuard(context)

        // Join multicast group on active Wi-Fi interface (and fallback default interfaces)
        val joined = mutableListOf<NetworkInterface>()
        val bindingGuard = object : MulticastGuard {
            override suspend fun <T> withMulticastLock(
                tag: String,
                block: suspend (WifiNetworkBinding?) -> T
            ): T = multicastGuard.withMulticastLock(tag) { binding ->
                if (binding != null) {
                    runCatching {
                        responderSocket.joinGroup(
                            InetSocketAddress(multicastGroup, responderPort),
                            binding.networkInterface
                        )
                        joined.add(binding.networkInterface)
                    }
                }
                val nics = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                for (nic in nics) {
                    if (runCatching { nic.isUp && nic.supportsMulticast() }.getOrDefault(false)) {
                        runCatching {
                            responderSocket.joinGroup(
                                InetSocketAddress(multicastGroup, responderPort),
                                nic
                            )
                            joined.add(nic)
                        }
                    }
                }
                if (joined.isEmpty()) {
                    @Suppress("DEPRECATION")
                    runCatching { responderSocket.joinGroup(multicastGroup) }
                }
                block(binding)
            }
        }

        val probeMatchXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"
                        xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"
                        xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"
                        xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
              <e:Header>
                <w:MessageID>uuid:e2e-probe-match-1</w:MessageID>
                <w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/ProbeMatches</w:Action>
              </e:Header>
              <e:Body>
                <d:ProbeMatches>
                  <d:ProbeMatch>
                    <w:EndpointReference>
                      <w:Address>urn:uuid:e2e-tapo-cam1</w:Address>
                    </w:EndpointReference>
                    <d:Types>dn:NetworkVideoTransmitter</d:Types>
                    <d:Scopes>onvif://www.onvif.org/name/Tapo%20Nursery%20C200 onvif://www.onvif.org/type/video_encoder</d:Scopes>
                    <d:XAddrs>http://10.0.2.2:8088/onvif/device_service</d:XAddrs>
                  </d:ProbeMatch>
                </d:ProbeMatches>
              </e:Body>
            </e:Envelope>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val responderRunning = java.util.concurrent.atomic.AtomicBoolean(true)
        val responderJob = launch(Dispatchers.IO) {
            val buf = ByteArray(16_384)
            while (responderRunning.get() && !responderSocket.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    responderSocket.receive(pkt)
                    val payload = pkt.data.copyOfRange(pkt.offset, pkt.offset + pkt.length)
                        .toString(Charsets.UTF_8)
                    if (payload.contains("Probe")) {
                        val reply = DatagramPacket(
                            probeMatchXml,
                            probeMatchXml.size,
                            pkt.address,
                            pkt.port
                        )
                        responderSocket.send(reply)
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    // continue loop
                } catch (_: Throwable) {
                    break
                }
            }
        }

        try {
            val discoveryClient = OnvifDiscoveryClient(
                multicastGuard = bindingGuard,
                pullParserProvider = AndroidXmlPullParserProvider(),
                lanPolicy = LanPolicy()
            )
            val discovered = discoveryClient.discover(
                timeoutMs = 2_000L,
                multicastGroup = "239.255.255.250",
                multicastPort = responderPort
            )
            assertEquals("Expected 1 discovered camera via emulator-local multicast", 1, discovered.size)
            val cam = discovered.single()
            assertEquals("10.0.2.2", cam.host)
            assertEquals(8088, cam.onvifPort)
            assertEquals("Tapo Nursery C200", cam.nameHint)
        } finally {
            responderRunning.set(false)
            runCatching { responderSocket.close() }
            responderJob.cancel()
        }
    }

    @Test
    fun onvifProbePtzAndPullPoint_againstHostMockServer() = runBlocking {
        ensureHostMockOnvifReachable()

        val clockProvider: ClockProvider = AndroidClockProvider()
        val monotonicClock: MonotonicClock = AndroidMonotonicClock()
        val pullParserProvider = AndroidXmlPullParserProvider()
        val lanPolicy = LanPolicy()

        val mediaPtzClient = OnvifMediaPtzClient(
            baseHttpClient = httpClient,
            pullParserProvider = pullParserProvider,
            clockProvider = clockProvider,
            lanPolicy = lanPolicy
        )
        val eventSubscriber = OnvifEventSubscriber(
            mediaPtzClient = mediaPtzClient,
            baseHttpClient = httpClient,
            pullParserProvider = pullParserProvider,
            clockProvider = clockProvider,
            monotonicClock = monotonicClock,
            lanPolicy = lanPolicy
        )

        val probeResult = mediaPtzClient.probeCamera(
            host = HOST_ALIAS,
            port = MOCK_ONVIF_PORT,
            username = MOCK_USER,
            password = MOCK_PASS
        )
        assertTrue("probeCamera failed: ${probeResult.exceptionOrNull()}", probeResult.isSuccess)
        val probe = probeResult.getOrThrow()
        assertEquals("profile_hd", probe.mainProfileToken)
        assertEquals("profile_sd", probe.subProfileToken)
        assertEquals("rtsp://$HOST_ALIAS:$rtspPort/cam1_hd", probe.mainStreamUri)
        assertEquals("rtsp://$HOST_ALIAS:$rtspPort/cam1_sd", probe.subStreamUri)
        assertTrue("Expected PTZ supported", probe.ptzSupported)
        assertTrue("Expected ONVIF motion supported", probe.onvifMotionSupported)

        val camera = CameraConfig(
            id = "e2e_cam1",
            displayName = "Nursery",
            enabled = true,
            host = HOST_ALIAS,
            onvifPort = MOCK_ONVIF_PORT,
            username = MOCK_USER,
            hasStoredPassword = true,
            clockOffsetMs = probe.clockOffsetMs,
            mainStreamUri = probe.mainStreamUri!!,
            subStreamUri = probe.subStreamUri!!,
            mainProfileToken = probe.mainProfileToken,
            subProfileToken = probe.subProfileToken,
            ptzSupported = probe.ptzSupported,
            ptzProfileToken = probe.ptzProfileToken,
            ptzTimeoutSupported = probe.ptzTimeoutSupported,
            ptzPanMin = probe.ptzPanMin,
            ptzPanMax = probe.ptzPanMax,
            ptzTiltMin = probe.ptzTiltMin,
            ptzTiltMax = probe.ptzTiltMax,
            onvifMotionSupported = probe.onvifMotionSupported
        )

        val moveResult = mediaPtzClient.continuousMove(camera, MOCK_PASS, pan = 0.5f, tilt = -0.25f)
        assertTrue("continuousMove failed: ${moveResult.exceptionOrNull()}", moveResult.isSuccess)

        val stopResult = mediaPtzClient.stopPtz(camera, MOCK_PASS)
        assertTrue("stopPtz failed: ${stopResult.exceptionOrNull()}", stopResult.isSuccess)

        // Start PullPoint subscription loop
        val healthEvents = CopyOnWriteArrayList<PullPointHealth>()
        val motionEvents = CopyOnWriteArrayList<AlertTriggerEvent>()
        val wifiSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

        val pullJob: Job = launch(Dispatchers.IO) {
            eventSubscriber.runLoop(
                camera = camera,
                password = MOCK_PASS,
                debounceSeconds = 1,
                onMotionDetected = { event -> motionEvents.add(event) },
                onHealthChanged = { health -> healthEvents.add(health) },
                wifiReconnectSignal = wifiSignal
            )
        }

        try {
            withTimeout(12_000L) {
                while (healthEvents.none { it is PullPointHealth.Connected }) {
                    delay(100L)
                }
            }
            // Initialized message must NOT trigger an alert
            assertTrue("Initialized PullMessages must not emit false motion", motionEvents.isEmpty())

            // Trigger motion on host mock server
            withContext(Dispatchers.IO) {
                val triggerReq = Request.Builder()
                    .url("http://$HOST_ALIAS:$MOCK_ONVIF_PORT/_test/trigger_motion")
                    .post("{}".toRequestBody())
                    .build()
                httpClient.newCall(triggerReq).execute().use { resp ->
                    assertTrue("trigger_motion HTTP ${resp.code}", resp.isSuccessful)
                }
            }

            withTimeout(10_000L) {
                while (motionEvents.isEmpty()) {
                    delay(100L)
                }
            }

            val event = motionEvents.first()
            assertEquals(TriggerType.ONVIF_MOTION, event.triggerType)
            assertEquals(camera.id, event.cameraId)
        } finally {
            pullJob.cancel()
            pullJob.join()
        }

        assertTrue("Expected PullPointHealth.Paused on cancel", healthEvents.lastOrNull() is PullPointHealth.Paused)

        val stats = withContext(Dispatchers.IO) { fetchMockStats() }
        assertTrue("Expected continuous_move_calls >= 1", stats.getInt("continuous_move_calls") >= 1)
        assertTrue("Expected stop_calls >= 1", stats.getInt("stop_calls") >= 1)
        assertEquals("Expected preset_calls == 0 (E2)", 0, stats.getInt("preset_calls"))
        assertTrue("Expected motion_events_sent >= 1", stats.getInt("motion_events_sent") >= 1)
    }

    @Test
    fun rtspConcurrentPlaybackAndMediaCapture_againstMediaMtx() = runBlocking {
        ensureHostMediaMtxReachable()

        val textureViews = ConcurrentHashMap<String, TextureView>()
        composeRule.setContent {
            Row {
                listOf("cam1_sd", "cam1_hd", "cam2_sd").forEach { camId ->
                    AndroidView(
                        modifier = Modifier.size(160.dp, 90.dp),
                        factory = { ctx ->
                            TextureView(ctx).also { tv ->
                                textureViews[camId] = tv
                            }
                        }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val audioFocusController = AudioFocusController()
        val streamManager = RtspStreamManager(
            playerFactory = Media3StreamPlayerFactory(
                context = context,
                audioFocusController = audioFocusController,
                monotonicClock = AndroidMonotonicClock()
            ),
            audioFocusController = audioFocusController,
            lanPolicy = LanPolicy()
        )
        val captureManager = MediaCaptureManager(
            context = context,
            streamManager = streamManager
        )

        val cam1Sd = CameraConfig(
            id = "cam1_sd",
            displayName = "Nursery SD",
            enabled = true,
            host = HOST_ALIAS,
            onvifPort = MOCK_ONVIF_PORT,
            username = "",
            hasStoredPassword = false,
            mainStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam1_hd",
            subStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam1_sd"
        )
        val cam1Hd = CameraConfig(
            id = "cam1_hd",
            displayName = "Nursery HD",
            enabled = true,
            host = HOST_ALIAS,
            onvifPort = MOCK_ONVIF_PORT,
            username = "",
            hasStoredPassword = false,
            mainStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam1_hd",
            subStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam1_sd"
        )
        val cam2Sd = CameraConfig(
            id = "cam2_sd",
            displayName = "Toddler AAC",
            enabled = true,
            host = HOST_ALIAS,
            onvifPort = MOCK_ONVIF_PORT,
            username = "",
            hasStoredPassword = false,
            mainStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam2_sd",
            subStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam2_sd"
        )

        try {
            withTimeout(10_000L) {
                while (textureViews.size < 3 || textureViews.values.any { !it.isAvailable }) {
                    delay(100L)
                }
            }

            textureViews.forEach { (id, tv) -> streamManager.attachSurface(id, tv) }

            streamManager.reconcileStreams(
                shouldStream = true,
                visibleCameraIds = listOf("cam1_sd", "cam1_hd", "cam2_sd"),
                cameras = listOf(cam1Sd, cam1Hd, cam2Sd),
                passwords = emptyMap(),
                qualityOverrides = mapOf("cam1_hd" to StreamQualityMode.FORCED_HD),
                layoutModeIsFullscreen = false,
                activeAudioCameraId = "cam1_sd",
                isMuted = false
            )

            // Wait until all 3 concurrent streams reach PLAYING with video dimensions
            withTimeout(25_000L) {
                while (true) {
                    val diags = streamManager.diagnosticsByCamera.value
                    val readyCount = listOf("cam1_sd", "cam1_hd", "cam2_sd").count { id ->
                        val d = diags[id]
                        d != null && d.state == PlayerPlaybackState.PLAYING && d.videoWidth > 0 && d.videoHeight > 0
                    }
                    if (readyCount == 3) break
                    delay(200L)
                }
            }

            val diagCam1Sd = streamManager.diagnosticsByCamera.value["cam1_sd"]!!
            val diagCam1Hd = streamManager.diagnosticsByCamera.value["cam1_hd"]!!
            val diagCam2Sd = streamManager.diagnosticsByCamera.value["cam2_sd"]!!
            assertEquals(640, diagCam1Sd.videoWidth)
            assertEquals(1280, diagCam1Hd.videoWidth)
            assertEquals(640, diagCam2Sd.videoWidth)

            // 1. Capture JPEG Snapshot on cam1_sd
            val tvCam1Sd = textureViews["cam1_sd"]!!
            val snapshotResult = captureManager.captureSnapshot(
                cameraId = "cam1_sd",
                cameraName = "Nursery",
                textureViewHandle = tvCam1Sd,
                videoWidth = diagCam1Sd.videoWidth,
                videoHeight = diagCam1Sd.videoHeight
            )
            assertTrue("Snapshot failed: ${snapshotResult.exceptionOrNull()}", snapshotResult.isSuccess)
            val snapshotName = snapshotResult.getOrThrow()
            verifyAndDeleteImageInMediaStore(snapshotName)

            // 2. Record FragmentedMp4Muxer MP4 on cam1_sd (H.264 + G.711 PCMU -> AAC)
            val startRecResult = captureManager.startRecording("cam1_sd", "Nursery")
            assertTrue("startRecording failed: ${startRecResult.exceptionOrNull()}", startRecResult.isSuccess)
            assertTrue(streamManager.isTierLocked("cam1_sd"))

            withTimeout(15_000L) {
                while ((captureManager.recordingElapsedSecByCamera.value["cam1_sd"] ?: 0L) < 3L) {
                    delay(200L)
                }
            }

            val stopRecResult = captureManager.stopRecording("cam1_sd")
            assertTrue("stopRecording failed: ${stopRecResult.exceptionOrNull()}", stopRecResult.isSuccess)
            val mp4Name = stopRecResult.getOrNull()
            assertNotNull("Expected non-null MP4 display name", mp4Name)
            assertFalse(streamManager.isTierLocked("cam1_sd"))

            verifyAndDeleteVideoWithMediaExtractor(mp4Name!!)
        } finally {
            streamManager.stopAndReleaseAll()
        }

        assertTrue(streamManager.diagnosticsByCamera.value.isEmpty())
        seedPersistentCameraForAdbChecks()
    }

    private fun verifyAndDeleteImageInMediaStore(displayName: String) {
        val resolver = context.contentResolver
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.IS_PENDING,
            MediaStore.Images.Media.SIZE
        )
        resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.Images.Media.DISPLAY_NAME} = ?",
            arrayOf(displayName),
            null
        )?.use { cursor ->
            assertTrue("Snapshot not found in MediaStore: $displayName", cursor.moveToFirst())
            val id = cursor.getLong(0)
            val isPending = cursor.getInt(1)
            val size = cursor.getLong(2)
            assertEquals("Expected IS_PENDING == 0 for $displayName", 0, isPending)
            assertTrue("Expected non-empty JPEG size", size > 0L)

            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            try {
                val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                assertNotNull("Decoded snapshot bitmap must not be null", decoded)
                assertTrue(decoded!!.width > 0 && decoded.height > 0)
                decoded.recycle()
            } finally {
                resolver.delete(uri, null, null)
            }
        } ?: fail("MediaStore image query returned null")
    }

    private fun verifyAndDeleteVideoWithMediaExtractor(displayName: String) {
        val resolver = context.contentResolver
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.IS_PENDING,
            MediaStore.Video.Media.SIZE
        )
        resolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.Video.Media.DISPLAY_NAME} = ?",
            arrayOf(displayName),
            null
        )?.use { cursor ->
            assertTrue("Recorded MP4 not found in MediaStore: $displayName", cursor.moveToFirst())
            val id = cursor.getLong(0)
            val isPending = cursor.getInt(1)
            val size = cursor.getLong(2)
            assertEquals("Expected IS_PENDING == 0 for $displayName", 0, isPending)
            assertTrue("Expected non-empty MP4 size", size > 0L)

            val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
            val pfd: ParcelFileDescriptor? = resolver.openFileDescriptor(uri, "r")
            assertNotNull("Unable to open ParcelFileDescriptor for $displayName", pfd)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(pfd!!.fileDescriptor)
                assertTrue("Expected at least 1 track in MP4", extractor.trackCount >= 1)
                var videoTrackIdx = -1
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/")) {
                        videoTrackIdx = i
                        assertTrue(fmt.getInteger(MediaFormat.KEY_WIDTH) > 0)
                        assertTrue(fmt.getInteger(MediaFormat.KEY_HEIGHT) > 0)
                    }
                }
                assertTrue("Expected video track in recorded MP4", videoTrackIdx >= 0)
                extractor.selectTrack(videoTrackIdx)
                val buf = java.nio.ByteBuffer.allocate(256 * 1024)
                val sampleSize = extractor.readSampleData(buf, 0)
                assertTrue("Expected readable encoded video sample in MP4", sampleSize > 0)
            } finally {
                runCatching { extractor.release() }
                runCatching { pfd?.close() }
                resolver.delete(uri, null, null)
            }
        } ?: fail("MediaStore video query returned null")
    }

    @Test
    fun seedPersistentCameraForE2eAdb() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val seedOnly = args.getString("seedOnly")?.equals("true", ignoreCase = true) == true
        val cameraCount = args.getString("cameraCount")?.toIntOrNull() ?: 1
        assumeTrue("Run only when seedOnly=true or e2eHostRequired=true", seedOnly || isHostRequired)
        seedPersistentCameraForAdbChecks(cameraCount = cameraCount)
    }

    private suspend fun seedPersistentCameraForAdbChecks(cameraCount: Int = 1) {
        val app = context.applicationContext as? BabyCamApplication ?: return
        val container = app.container
        val existingIds = container.cameraRepository.getAll().map { it.id }
        for (oldId in existingIds) {
            if (oldId != "cam-e2e-1" && !(cameraCount >= 2 && oldId == "cam-e2e-2")) {
                container.cameraRepository.delete(oldId)
            }
        }

        val cam1 = CameraConfig(
            id = "cam-e2e-1",
            displayName = "Nursery",
            enabled = true,
            host = HOST_ALIAS,
            onvifPort = MOCK_ONVIF_PORT,
            username = MOCK_USER,
            hasStoredPassword = true,
            mainStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam1_hd",
            subStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam1_sd",
            mainProfileToken = "profile_hd",
            subProfileToken = "profile_sd",
            ptzSupported = true,
            ptzProfileToken = "profile_hd",
            ptzTimeoutSupported = true,
            onvifMotionSupported = true,
            tapoCameraName = "Nursery",
            sortOrder = 0
        )
        val sched1 = CameraSchedule(
            id = "sched-e2e-1",
            cameraId = cam1.id,
            name = "E2E All-Day Nursery",
            enabled = true,
            activeDays = DayOfWeek.entries.toSet(),
            startTime = LocalTime.of(0, 0),
            endTime = LocalTime.of(0, 0),
            isAllDay = true,
            triggers = setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION)
        )
        container.cameraRepository.upsert(cam1, MOCK_PASS)
        container.scheduleRepository.upsert(sched1)

        if (cameraCount >= 2) {
            val cam2 = CameraConfig(
                id = "cam-e2e-2",
                displayName = "Toddler",
                enabled = true,
                host = HOST_ALIAS,
                onvifPort = MOCK_ONVIF_PORT_CAM2,
                username = MOCK_USER,
                hasStoredPassword = true,
                mainStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam2_sd",
                subStreamUri = "rtsp://$HOST_ALIAS:$rtspPort/cam2_sd",
                mainProfileToken = "profile_sd",
                subProfileToken = "profile_sd",
                ptzSupported = false,
                onvifMotionSupported = false,
                tapoCameraName = "Toddler",
                sortOrder = 1
            )
            val sched2 = CameraSchedule(
                id = "sched-e2e-2",
                cameraId = cam2.id,
                name = "E2E All-Day Toddler",
                enabled = true,
                activeDays = DayOfWeek.entries.toSet(),
                startTime = LocalTime.of(0, 0),
                endTime = LocalTime.of(0, 0),
                isAllDay = true,
                triggers = setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION)
            )
            container.cameraRepository.upsert(cam2, MOCK_PASS)
            container.scheduleRepository.upsert(sched2)
        }

        container.userPreferencesRepository.update {
            it.copy(
                monitoringEnabled = true,
                tapoPackageName = "com.tplink.iot",
                triggerDebounceSeconds = 2
            )
        }
    }

    private suspend fun ensureHostMockOnvifReachable() {
        val reachable = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("http://$HOST_ALIAS:$MOCK_ONVIF_PORT/healthz")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        if (!reachable) {
            if (isHostRequired) {
                fail("Host mock ONVIF server is unreachable at http://$HOST_ALIAS:$MOCK_ONVIF_PORT/healthz")
            } else {
                assumeTrue(
                    "Host mock ONVIF server unreachable at $HOST_ALIAS:$MOCK_ONVIF_PORT (run ./tools/e2e/run_e2e_emulator.sh)",
                    false
                )
            }
        }
    }

    private suspend fun ensureHostMediaMtxReachable() {
        val reachable = withContext(Dispatchers.IO) {
            runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(HOST_ALIAS, rtspPort), 1_500)
                    true
                }
            }.getOrDefault(false)
        }
        if (!reachable) {
            if (isHostRequired) {
                fail("Host MediaMTX RTSP server is unreachable at $HOST_ALIAS:$rtspPort")
            } else {
                assumeTrue(
                    "Host MediaMTX RTSP server unreachable at $HOST_ALIAS:$rtspPort (run ./tools/e2e/run_e2e_emulator.sh)",
                    false
                )
            }
        }
    }

    private fun fetchMockStats(): JSONObject {
        val req = Request.Builder()
            .url("http://$HOST_ALIAS:$MOCK_ONVIF_PORT/_test/stats")
            .get()
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            assertTrue("GET /_test/stats failed: HTTP ${resp.code}", resp.isSuccessful)
            JSONObject(resp.body!!.string())
        }
    }

    companion object {
        private const val HOST_ALIAS = "10.0.2.2"
        private const val MOCK_ONVIF_PORT = 8088
        private const val MOCK_ONVIF_PORT_CAM2 = 8089
        private const val DEFAULT_RTSP_PORT = 8554
        private const val MOCK_USER = "babycam"
        private const val MOCK_PASS = "secret123"
    }
}

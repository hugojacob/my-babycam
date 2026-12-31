/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.TextureView
import androidx.test.core.app.ApplicationProvider
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.core.streaming.RecordingSink
import com.babycam.core.streaming.StreamPlayer
import com.babycam.core.streaming.StreamPlayerFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MediaCaptureManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixedClock = object : ClockProvider {
        override fun now(): Instant = Instant.parse("2026-12-30T15:30:45Z")
        override fun zoneId(): ZoneId = ZoneId.of("UTC")
    }

    private fun makeCamera(id: String): CameraConfig = CameraConfig(
        id = id,
        displayName = "Nursery Crib!",
        enabled = true,
        host = "192.168.1.50",
        username = "admin",
        hasStoredPassword = true,
        mainStreamUri = "rtsp://192.168.1.50:554/stream1",
        subStreamUri = "rtsp://192.168.1.50:554/stream2"
    )

    @Test
    fun `StatFs under 100MB rejects both snapshot and recording`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val streamManager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer = FakeCapturePlayer(cameraId)
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val bridge = InMemoryMediaStoreBridge()
        val captureManager = MediaCaptureManager(
            context = context,
            streamManager = streamManager,
            ioDispatcher = dispatcher,
            clockProvider = fixedClock,
            storageSpaceChecker = { 50L * 1024L * 1024L }, // 50 MB < 100 MB
            mediaStoreBridge = bridge
        )

        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val snapResult = captureManager.captureSnapshot("cam1", "Nursery", bmp, 640, 360)
        assertTrue(snapResult.isFailure)

        val recResult = captureManager.startRecording("cam1", "Nursery")
        assertTrue(recResult.isFailure)
        assertTrue(bridge.insertedImages.isEmpty())
        assertTrue(bridge.createdSinks.isEmpty())
    }

    @Test
    fun `captureSnapshot caps TextureView getBitmap at 1920x1080 and saves JPEG to Pictures BabyCam`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val streamManager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer = FakeCapturePlayer(cameraId)
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val bridge = InMemoryMediaStoreBridge()
        val captureManager = MediaCaptureManager(
            context = context,
            streamManager = streamManager,
            ioDispatcher = dispatcher,
            clockProvider = fixedClock,
            storageSpaceChecker = { 500L * 1024L * 1024L },
            mediaStoreBridge = bridge
        )

        var requestedWidth = -1
        var requestedHeight = -1
        val fakeTextureView = object : TextureView(context) {
            override fun isAvailable(): Boolean = true
            override fun getBitmap(width: Int, height: Int): Bitmap {
                requestedWidth = width
                requestedHeight = height
                return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            }
        }

        val result = captureManager.captureSnapshot(
            cameraId = "cam1",
            cameraName = "Nursery Crib!",
            textureViewHandle = fakeTextureView,
            videoWidth = 2560, // exceeds 1920 cap
            videoHeight = 1440 // exceeds 1080 cap
        )

        assertTrue(result.isSuccess)
        assertEquals(1920, requestedWidth)
        assertEquals(1080, requestedHeight)
        val fileName = result.getOrThrow()
        assertEquals("BabyCam_Nursery_Crib_20261230_153045.jpg", fileName)
        assertEquals(1, bridge.insertedImages.size)
        assertEquals(MediaCaptureManager.PICTURES_RELATIVE_PATH, bridge.insertedImages.first().second)
        assertTrue(bridge.completedUris.isNotEmpty())

        val jpegBytes = bridge.imageStreams.values.first().toByteArray()
        assertTrue(jpegBytes.size > 100)
        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
        assertNotNull(decoded)
    }

    @Test
    fun `sweepOrphanedPendingMedia uses 5-minute cutoff`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val streamManager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer = FakeCapturePlayer(cameraId)
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val bridge = InMemoryMediaStoreBridge()
        val captureManager = MediaCaptureManager(
            context = context,
            streamManager = streamManager,
            ioDispatcher = dispatcher,
            clockProvider = fixedClock,
            storageSpaceChecker = { 500L * 1024L * 1024L },
            mediaStoreBridge = bridge
        )

        captureManager.sweepOrphanedPendingMedia()

        val expectedCutoff = fixedClock.now().epochSecond - 300L
        assertEquals(expectedCutoff, bridge.lastSweepCutoffEpochSec)
    }

    @Test
    fun `recording enforces 30 min cap and finalizeActiveRecordings runs NonCancellable within 1500ms`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var fakeMonoMs = 1_000L
        val monoClock = object : MonotonicClock {
            override fun elapsedRealtimeMs(): Long = fakeMonoMs
        }
        val stopDelay = CompletableDeferred<Unit>()
        val createdPlayers = mutableMapOf<String, FakeCapturePlayer>()
        val streamManager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer =
                    FakeCapturePlayer(cameraId, stopDelay = null).also { createdPlayers[cameraId] = it }
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        streamManager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1"),
            cameras = listOf(makeCamera("cam1")),
            passwords = mapOf("cam1" to "pw"),
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = true,
            activeAudioCameraId = "cam1",
            isMuted = false
        )

        val bridge = InMemoryMediaStoreBridge()
        val captureManager = MediaCaptureManager(
            context = context,
            streamManager = streamManager,
            ioDispatcher = dispatcher,
            clockProvider = fixedClock,
            monotonicClock = monoClock,
            storageSpaceChecker = { 500L * 1024L * 1024L },
            mediaStoreBridge = bridge
        )

        assertTrue(captureManager.startRecording("cam1", "Nursery").isSuccess)
        assertEquals(setOf("cam1"), captureManager.activeRecordingCameraIds.value)
        assertEquals(MediaCaptureManager.MOVIES_RELATIVE_PATH, bridge.createdSinks.first().second)

        // Advance past 30 min (1800 s) -> ticker automatically triggers stopRecording("cam1"):
        fakeMonoMs += 1_800_000L
        advanceTimeBy(1_000L)
        repeat(4) { runCurrent() }
        assertTrue(captureManager.activeRecordingCameraIds.value.isEmpty())
        assertTrue(captureManager.recordingElapsedSecByCamera.value.isEmpty())

        // Now test finalizeActiveRecordings() NonCancellable + 1500 ms bound:
        val slowStreamManager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer =
                    FakeCapturePlayer(cameraId, stopDelay = stopDelay)
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        slowStreamManager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1"),
            cameras = listOf(makeCamera("cam1")),
            passwords = mapOf("cam1" to "pw"),
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = true,
            activeAudioCameraId = "cam1",
            isMuted = false
        )
        val slowCapture = MediaCaptureManager(
            context = context,
            streamManager = slowStreamManager,
            ioDispatcher = dispatcher,
            clockProvider = fixedClock,
            monotonicClock = monoClock,
            storageSpaceChecker = { 500L * 1024L * 1024L },
            mediaStoreBridge = bridge
        )
        assertTrue(slowCapture.startRecording("cam1", "Nursery").isSuccess)
        assertEquals(setOf("cam1"), slowCapture.activeRecordingCameraIds.value)

        val finalizeJob = launch { slowCapture.finalizeActiveRecordings() }
        runCurrent()
        // Advance 1_500 ms -> finalizeActiveRecordings must return bounded at 1_500 ms even if stopDelay never completes!
        advanceTimeBy(1_500L)
        runCurrent()
        assertTrue(finalizeJob.isCompleted)
        stopDelay.complete(Unit)
    }

    private class InMemoryMediaStoreBridge : MediaStoreBridge {
        val insertedImages = mutableListOf<Pair<String, String>>()
        val imageStreams = mutableMapOf<Uri, ByteArrayOutputStream>()
        val completedUris = mutableSetOf<Uri>()
        val deletedUris = mutableSetOf<Uri>()
        val createdSinks = mutableListOf<Pair<String, String>>()
        var lastSweepCutoffEpochSec: Long? = null
        private var nextId = 1

        override fun insertPendingImage(displayName: String, relativePath: String): Uri {
            insertedImages.add(displayName to relativePath)
            val uri = Uri.parse("content://media/external/images/media/${nextId++}")
            imageStreams[uri] = ByteArrayOutputStream()
            return uri
        }

        override fun openOutputStream(uri: Uri): OutputStream? = imageStreams[uri]

        override fun markNotPending(uri: Uri) {
            completedUris.add(uri)
        }

        override fun delete(uri: Uri) {
            deletedUris.add(uri)
        }

        override fun createRecordingSink(displayName: String, relativePath: String): RecordingSink {
            createdSinks.add(displayName to relativePath)
            return object : RecordingSink {
                override val displayName: String = displayName
                override fun openFileDescriptor(): Any = Any()
                override suspend fun markComplete() {}
                override suspend fun abortAndDelete() {}
                override fun close() {}
            }
        }

        override fun sweepOrphanedPending(olderThanEpochSeconds: Long): Int {
            lastSweepCutoffEpochSec = olderThanEpochSeconds
            return 2
        }
    }

    private class FakeCapturePlayer(
        cameraId: String,
        private val stopDelay: CompletableDeferred<Unit>? = null
    ) : StreamPlayer {
        private val _diagnostics = MutableStateFlow(
            PlayerDiagnostics(cameraId, ResolvedStreamTier.HD_MAIN, PlayerPlaybackState.PLAYING)
        )
        override val diagnostics: StateFlow<PlayerDiagnostics> = _diagnostics.asStateFlow()

        override fun attachSurface(surfaceHandle: Any) {}
        override fun detachSurface() {}
        override fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean) {}
        override fun setAudioMode(audioEnabled: Boolean, muted: Boolean) {}
        override fun startRecording(sink: RecordingSink): Result<Unit> {
            _diagnostics.update { it.copy(isRecording = true) }
            return Result.success(Unit)
        }

        override suspend fun stopRecording(): Result<String?> {
            stopDelay?.await()
            _diagnostics.update { it.copy(isRecording = false) }
            return Result.success("clip.mp4")
        }

        override fun stopAndRelease() {}
    }
}

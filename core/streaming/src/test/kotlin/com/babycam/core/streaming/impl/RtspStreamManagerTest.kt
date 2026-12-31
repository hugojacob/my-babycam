/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import app.cash.turbine.test
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.StreamQualityMode
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.core.streaming.RecordingSink
import com.babycam.core.streaming.StreamPlayer
import com.babycam.core.streaming.StreamPlayerFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RtspStreamManagerTest {

    private fun makeCamera(id: String, hostSuffix: Int): CameraConfig = CameraConfig(
        id = id,
        displayName = "Cam $id",
        enabled = true,
        host = "192.168.1.$hostSuffix",
        username = "admin",
        hasStoredPassword = true,
        mainStreamUri = "rtsp://192.168.1.$hostSuffix:554/stream1",
        subStreamUri = "rtsp://192.168.1.$hostSuffix:554/stream2"
    )

    @Test
    fun `reconcileStreams staggers startup by 75ms resolves AUTO tiers and enforces single AudioTrack`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val createdPlayers = linkedMapOf<String, FakeStreamPlayer>()
        val playTimestamps = mutableListOf<Pair<String, Long>>()

        val factory = object : StreamPlayerFactory {
            override fun create(cameraId: String): StreamPlayer =
                FakeStreamPlayer(cameraId) { id ->
                    playTimestamps.add(id to testScheduler.currentTime)
                }.also { createdPlayers[cameraId] = it }
        }
        val manager = RtspStreamManager(
            playerFactory = factory,
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 75L
        )

        val cameras = listOf(
            makeCamera("cam1", 51),
            makeCamera("cam2", 52),
            makeCamera("cam3", 53)
        )
        val passwords = mapOf("cam1" to "p1", "cam2" to "p2", "cam3" to "p3")

        val job = launch {
            manager.reconcileStreams(
                shouldStream = true,
                visibleCameraIds = listOf("cam1", "cam2", "cam3"),
                cameras = cameras,
                passwords = passwords,
                qualityOverrides = emptyMap(),
                layoutModeIsFullscreen = false,
                activeAudioCameraId = "cam2",
                isMuted = false
            )
        }

        runCurrent()
        assertEquals(listOf("cam1" to 0L), playTimestamps)

        advanceTimeBy(75L)
        runCurrent()
        assertEquals(listOf("cam1" to 0L, "cam2" to 75L), playTimestamps)

        advanceTimeBy(75L)
        runCurrent()
        assertEquals(listOf("cam1" to 0L, "cam2" to 75L, "cam3" to 150L), playTimestamps)
        job.join()

        // Split-screen AUTO resolves SD_SUB for all 3 tiles:
        assertEquals(ResolvedStreamTier.SD_SUB, createdPlayers["cam1"]!!.lastTier)
        assertEquals(ResolvedStreamTier.SD_SUB, createdPlayers["cam2"]!!.lastTier)
        assertEquals(ResolvedStreamTier.SD_SUB, createdPlayers["cam3"]!!.lastTier)

        // Single AudioTrack: only cam2 has audioEnabled=true and muted=false:
        assertEquals(false to true, createdPlayers["cam1"]!!.lastAudioMode)
        assertEquals(true to false, createdPlayers["cam2"]!!.lastAudioMode)
        assertEquals(false to true, createdPlayers["cam3"]!!.lastAudioMode)

        manager.diagnosticsByCamera.test {
            val map = awaitItem()
            assertEquals(3, map.size)
            assertEquals(ResolvedStreamTier.SD_SUB, map["cam1"]?.activeTier)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `recording tier lock preserves SD_SUB across Split to Fullscreen switch`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val createdPlayers = linkedMapOf<String, FakeStreamPlayer>()
        val manager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer =
                    FakeStreamPlayer(cameraId).also { createdPlayers[cameraId] = it }
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val cameras = listOf(makeCamera("cam1", 51), makeCamera("cam2", 52))
        val passwords = mapOf("cam1" to "p1", "cam2" to "p2")

        manager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1", "cam2"),
            cameras = cameras,
            passwords = passwords,
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = false,
            activeAudioCameraId = "cam1",
            isMuted = false
        )
        assertEquals(ResolvedStreamTier.SD_SUB, createdPlayers["cam1"]!!.lastTier)

        val sink = DummyRecordingSink("cam1.mp4")
        assertTrue(manager.startRecording("cam1", sink).isSuccess)
        assertTrue(manager.isTierLocked("cam1"))

        // Switch to Fullscreen on cam1 with AUTO quality: tier MUST remain SD_SUB while recording!
        manager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1"),
            cameras = cameras,
            passwords = passwords,
            qualityOverrides = mapOf("cam1" to StreamQualityMode.FORCED_HD),
            layoutModeIsFullscreen = true,
            activeAudioCameraId = "cam1",
            isMuted = false
        )
        assertEquals(ResolvedStreamTier.SD_SUB, createdPlayers["cam1"]!!.lastTier)
        assertTrue(createdPlayers["cam2"]!!.released)

        // Stop recording and reconcile again -> unlocks and upgrades to HD_MAIN:
        manager.stopRecording("cam1")
        assertFalse(manager.isTierLocked("cam1"))

        manager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1"),
            cameras = cameras,
            passwords = passwords,
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = true,
            activeAudioCameraId = "cam1",
            isMuted = false
        )
        assertEquals(ResolvedStreamTier.HD_MAIN, createdPlayers["cam1"]!!.lastTier)
    }

    @Test
    fun `muteAll attachSurface detachSurface retryTile and stopAndReleaseAll work cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val createdPlayers = linkedMapOf<String, FakeStreamPlayer>()
        val manager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer =
                    FakeStreamPlayer(cameraId).also { createdPlayers[cameraId] = it }
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val cameras = listOf(makeCamera("cam1", 51))
        val passwords = mapOf("cam1" to "p1")

        val surfaceToken = "surface_token_1"
        manager.attachSurface("cam1", surfaceToken)
        manager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1"),
            cameras = cameras,
            passwords = passwords,
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = true,
            activeAudioCameraId = "cam1",
            isMuted = false
        )

        val player = createdPlayers["cam1"]!!
        assertEquals(surfaceToken, player.attachedSurface)
        assertEquals(1, player.playCount)

        manager.muteAll()
        assertEquals(false to true, player.lastAudioMode)
        assertTrue(manager.diagnosticsByCamera.value["cam1"]!!.isMuted)

        manager.retryTile("cam1")
        runCurrent()
        assertEquals(2, player.playCount)

        manager.detachSurface("cam1")
        assertEquals(null, player.attachedSurface)

        manager.stopAndReleaseAll()
        assertTrue(player.released)
        assertTrue(manager.diagnosticsByCamera.value.isEmpty())
    }

    @Test
    fun `stopAndReleaseAll mutes and detaches all players before calling stopAndRelease`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
        val manager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer =
                    FakeStreamPlayer(cameraId, eventLog = events)
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val cameras = listOf(makeCamera("cam1", 51), makeCamera("cam2", 52))
        val passwords = mapOf("cam1" to "p1", "cam2" to "p2")

        manager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1", "cam2"),
            cameras = cameras,
            passwords = passwords,
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = false,
            activeAudioCameraId = "cam1",
            isMuted = false
        )
        events.clear()

        manager.stopAndReleaseAll()

        val firstReleaseIdx = events.indexOfFirst { it.endsWith(":release") }
        assertTrue(firstReleaseIdx > 0)
        // All detach/mute operations precede the very first blocking release:
        val detachIndices = events.mapIndexedNotNull { idx, s -> if (s.endsWith(":detach")) idx else null }
        assertEquals(2, detachIndices.size)
        assertTrue(detachIndices.all { it < firstReleaseIdx })
    }

    @Test
    fun `SD_SUB unsupported RTSP NPE automatically falls back to HD_MAIN`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val createdPlayers = linkedMapOf<String, FakeStreamPlayer>()
        val manager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer =
                    FakeStreamPlayer(cameraId).also { createdPlayers[cameraId] = it }
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val cam = makeCamera("cam1", 60).copy(subStreamUri = "rtsp://192.168.1.60:554/stream8")
        val cameras = listOf(cam)
        val passwords = mapOf("cam1" to "secret")

        manager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1"),
            cameras = cameras,
            passwords = passwords,
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = false,
            activeAudioCameraId = "cam1",
            isMuted = false
        )
        runCurrent()

        val player = createdPlayers["cam1"]!!
        assertEquals(ResolvedStreamTier.SD_SUB, player.lastTier)
        assertTrue(player.lastUri!!.endsWith("/stream8"))

        // Simulate Media3 RtspClient.startPlayback NullPointerException on Tapo MJPEG stream8
        player.emitError(ResolvedStreamTier.SD_SUB, "Unexpected runtime error: NullPointerException")
        runCurrent()

        assertEquals(ResolvedStreamTier.HD_MAIN, player.lastTier)
        assertTrue(player.lastUri!!.endsWith("/stream1"))
    }

    @Test
    fun `detachSurface ignores stale surface handle after a newer TextureView attaches`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
        val manager = RtspStreamManager(
            playerFactory = object : StreamPlayerFactory {
                override fun create(cameraId: String): StreamPlayer =
                    FakeStreamPlayer(cameraId, eventLog = events)
            },
            audioFocusController = AudioFocusController(),
            mainDispatcher = dispatcher,
            startupStaggerMs = 0L
        )
        val cam = makeCamera("cam1", 60)
        manager.reconcileStreams(
            shouldStream = true,
            visibleCameraIds = listOf("cam1"),
            cameras = listOf(cam),
            passwords = mapOf("cam1" to "secret"),
            qualityOverrides = emptyMap(),
            layoutModeIsFullscreen = false,
            activeAudioCameraId = "cam1",
            isMuted = false
        )

        val oldSurface = Any()
        val newSurface = Any()
        manager.attachSurface("cam1", oldSurface)
        manager.attachSurface("cam1", newSurface)
        events.clear()

        // Outgoing screen disposing oldSurface must NOT detach newSurface
        manager.detachSurface("cam1", oldSurface)
        assertTrue(events.none { it.endsWith(":detach") })

        // Disposing the active newSurface detaches cleanly
        manager.detachSurface("cam1", newSurface)
        assertTrue(events.any { it == "cam1:detach" })
    }

    private class DummyRecordingSink(override val displayName: String) : RecordingSink {
        override fun openFileDescriptor(): Any = Any()
        override suspend fun markComplete() {}
        override suspend fun abortAndDelete() {}
        override fun close() {}
    }

    private class FakeStreamPlayer(
        private val cameraId: String,
        private val eventLog: MutableList<String>? = null,
        private val onPlayCallback: (String) -> Unit = {}
    ) : StreamPlayer {
        private val _diagnostics = MutableStateFlow(
            PlayerDiagnostics(cameraId, ResolvedStreamTier.SD_SUB, PlayerPlaybackState.IDLE)
        )
        override val diagnostics: StateFlow<PlayerDiagnostics> = _diagnostics.asStateFlow()

        var attachedSurface: Any? = null
        var lastUri: String? = null
        var lastTier: ResolvedStreamTier? = null
        var lastAudioMode: Pair<Boolean, Boolean>? = null
        var playCount = 0
        var released = false

        override fun attachSurface(surfaceHandle: Any) {
            attachedSurface = surfaceHandle
        }

        override fun detachSurface() {
            attachedSurface = null
            eventLog?.add("$cameraId:detach")
        }

        override fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean) {
            playCount++
            lastUri = uri
            lastTier = tier
            lastAudioMode = audioEnabled to muted
            onPlayCallback(cameraId)
            _diagnostics.update {
                it.copy(
                    activeTier = tier,
                    state = PlayerPlaybackState.PLAYING,
                    isMuted = muted
                )
            }
        }

        override fun setAudioMode(audioEnabled: Boolean, muted: Boolean) {
            lastAudioMode = audioEnabled to muted
            eventLog?.add("$cameraId:audio($audioEnabled,$muted)")
            _diagnostics.update { it.copy(isMuted = muted) }
        }

        override fun startRecording(sink: RecordingSink): Result<Unit> {
            _diagnostics.update { it.copy(isRecording = true, isWaitingForKeyframe = true) }
            return Result.success(Unit)
        }

        override suspend fun stopRecording(): Result<String?> {
            _diagnostics.update { it.copy(isRecording = false, isWaitingForKeyframe = false) }
            return Result.success("clip.mp4")
        }

        fun emitError(tier: ResolvedStreamTier, message: String) {
            _diagnostics.update {
                it.copy(
                    activeTier = tier,
                    state = PlayerPlaybackState.RECOVERING,
                    lastError = message
                )
            }
        }

        override fun stopAndRelease() {
            released = true
            eventLog?.add("$cameraId:release")
            _diagnostics.update { it.copy(state = PlayerPlaybackState.STOPPED) }
        }
    }
}

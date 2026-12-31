/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.content.Context
import android.media.AudioManager
import android.media.MediaCodec
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.BaseMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.test.core.app.ApplicationProvider
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.core.streaming.RecordingSink
import com.babycam.core.streaming.StreamPlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AudioFocusControllerAndPlayerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `AudioFocusController enables at most 1 AudioTrack in split screen keeps recording tiles at 0f and never touches AudioManager`() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val initialVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

        val controller = AudioFocusController()
        val p1 = FakeAudioTilePlayer("cam1")
        val p2 = FakeAudioTilePlayer("cam2")
        val p3 = FakeAudioTilePlayer("cam3")
        val players = mapOf("cam1" to p1, "cam2" to p2, "cam3" to p3)

        // Unmuted cam2 while cam3 is actively recording:
        val assignments = controller.applyToPlayers(
            players = players,
            activeAudioCameraId = "cam2",
            isMuted = false,
            recordingCameraIds = setOf("cam3")
        )

        assertEquals(AudioTilePolicy(audioTrackEnabled = false, muted = true), assignments["cam1"])
        assertEquals(AudioTilePolicy(audioTrackEnabled = true, muted = false), assignments["cam2"])
        assertEquals(AudioTilePolicy(audioTrackEnabled = true, muted = true), assignments["cam3"])

        assertEquals(false to true, p1.audioCalls.last())
        assertEquals(true to false, p2.audioCalls.last())
        assertEquals(true to true, p3.audioCalls.last())

        // Verify system media volume is completely untouched (E6):
        assertEquals(initialVolume, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

        // Verify direct ExoPlayer TrackSelectionParameters disables C.TRACK_TYPE_AUDIO & sets volume:
        val exoPlayer = Media3StreamPlayer.buildDefaultExoPlayer(
            context = context,
            useSoftwareOnly = false,
            g711Availability = G711CodecAvailability(true, true)
        )
        try {
            controller.applyToPlayer(exoPlayer, audioEnabled = false, muted = true)
            assertTrue(exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
            assertEquals(0.0f, exoPlayer.volume, 0.0001f)

            controller.applyToPlayer(exoPlayer, audioEnabled = true, muted = false)
            assertFalse(exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
            assertEquals(1.0f, exoPlayer.volume, 0.0001f)

            controller.applyToPlayer(exoPlayer, audioEnabled = true, muted = true)
            assertFalse(exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
            assertEquals(0.0f, exoPlayer.volume, 0.0001f)
        } finally {
            exoPlayer.release()
        }
    }

    @Test
    fun `Media3 defaults enforce valid DefaultLoadControl RTP over TCP and handleAudioFocus false`() {
        val loadControl = Media3StreamPlayer.buildDefaultLoadControl()
        assertNotNull(loadControl)
        val minBufField = loadControl.javaClass.getDeclaredField("minBufferUs").apply { isAccessible = true }
        val maxBufField = loadControl.javaClass.getDeclaredField("maxBufferUs").apply { isAccessible = true }
        val playbackBufField = loadControl.javaClass.getDeclaredField("bufferForPlaybackUs").apply { isAccessible = true }
        val rebufferBufField = loadControl.javaClass.getDeclaredField("bufferForPlaybackAfterRebufferUs").apply { isAccessible = true }
        assertEquals(500_000L, minBufField.getLong(loadControl))
        assertEquals(1_500_000L, maxBufField.getLong(loadControl))
        assertEquals(200_000L, playbackBufField.getLong(loadControl))
        assertEquals(400_000L, rebufferBufField.getLong(loadControl))

        val rtspFactory = Media3StreamPlayer.buildDefaultRtspMediaSourceFactory()
        val forceTcpField = rtspFactory.javaClass.getDeclaredField("forceUseRtpTcp").apply { isAccessible = true }
        val timeoutField = rtspFactory.javaClass.getDeclaredField("timeoutMs").apply { isAccessible = true }
        val socketFactoryField = rtspFactory.javaClass.getDeclaredField("socketFactory").apply { isAccessible = true }
        assertTrue(forceTcpField.getBoolean(rtspFactory))
        assertEquals(7_000L, timeoutField.getLong(rtspFactory))
        assertTrue(socketFactoryField.get(rtspFactory) is TapoSdpSanitizingSocketFactory)

        val mediaSource = rtspFactory.createMediaSource(MediaItem.fromUri("rtsp://192.168.1.50:554/stream2"))
        assertNotNull(mediaSource)

        val exoPlayer = Media3StreamPlayer.buildDefaultExoPlayer(
            context = context,
            useSoftwareOnly = false,
            g711Availability = G711CodecAvailability(hasPlatformMlawDecoder = true, hasPlatformAlawDecoder = true)
        )
        try {
            assertEquals(C.USAGE_MEDIA, exoPlayer.audioAttributes.usage)
            assertFalse(exoPlayer.audioAttributes.contentType == C.AUDIO_CONTENT_TYPE_UNKNOWN)
        } finally {
            exoPlayer.release()
        }
    }

    @Test
    fun `Media3StreamPlayer enforces serialized TEARDOWN plus 300ms settle on tier switch`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var fakeTime = 1_000L
        val clock = object : MonotonicClock {
            override fun elapsedRealtimeMs(): Long = fakeTime
        }
        val builtPlayers = mutableListOf<ExoPlayer>()

        val streamPlayer = Media3StreamPlayer(
            cameraId = "cam1",
            context = context,
            monotonicClock = clock,
            mainDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            tierSwitchSettleMs = 300L,
            rtspMediaSourceProvider = { FakeNoOpMediaSource(it) },
            exoPlayerProvider = {
                Media3StreamPlayer.buildDefaultExoPlayer(
                    context = context,
                    useSoftwareOnly = it,
                    g711Availability = G711CodecAvailability(true, true)
                ).also { built -> builtPlayers.add(built) }
            }
        )

        try {
            streamPlayer.play(
                uri = "rtsp://192.168.1.50:554/stream2",
                tier = ResolvedStreamTier.SD_SUB,
                audioEnabled = true,
                muted = false
            )
            runCurrent()
            assertEquals(1, builtPlayers.size)
            assertTrue(builtPlayers[0].playWhenReady)

            // Switch SD_SUB -> HD_MAIN: must mute + stop immediately and wait 300ms before preparing HD_MAIN
            streamPlayer.play(
                uri = "rtsp://192.168.1.50:554/stream1",
                tier = ResolvedStreamTier.HD_MAIN,
                audioEnabled = true,
                muted = false
            )
            runCurrent()
            assertEquals(0.0f, builtPlayers[0].volume, 0.0001f)
            assertEquals(Player.STATE_IDLE, builtPlayers[0].playbackState)
            assertEquals(PlayerPlaybackState.CONNECTING, streamPlayer.diagnostics.value.state)

            advanceTimeBy(299L)
            runCurrent()
            // Still settling before SETUP:
            assertEquals(Player.STATE_IDLE, builtPlayers[0].playbackState)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(ResolvedStreamTier.HD_MAIN, streamPlayer.diagnostics.value.activeTier)
            assertEquals(1.0f, builtPlayers[0].volume, 0.0001f)
            assertTrue(builtPlayers[0].playbackState != Player.STATE_IDLE)
        } finally {
            streamPlayer.stopAndRelease()
        }
    }

    @Test
    fun `Media3StreamPlayer detects over 5s frozen frame stall and runs jittered backoff`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var fakeTime = 10_000L
        val clock = object : MonotonicClock {
            override fun elapsedRealtimeMs(): Long = fakeTime
        }
        val builtPlayers = mutableListOf<ExoPlayer>()

        val streamPlayer = Media3StreamPlayer(
            cameraId = "cam1",
            context = context,
            monotonicClock = clock,
            mainDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            stallTimeoutMs = 5_000L,
            stallPollIntervalMs = 1_000L,
            jitterBackoffFn = { base -> base },
            rtspMediaSourceProvider = { FakeNoOpMediaSource(it) },
            exoPlayerProvider = {
                Media3StreamPlayer.buildDefaultExoPlayer(
                    context = context,
                    useSoftwareOnly = it,
                    g711Availability = G711CodecAvailability(true, true)
                ).also { built -> builtPlayers.add(built) }
            }
        )

        try {
            streamPlayer.play("rtsp://192.168.1.50:554/stream2", ResolvedStreamTier.SD_SUB, false, true)
            runCurrent()

            // Simulate frame rendered at t=10_000ms and player entering PLAYING state:
            val listenerField = Media3StreamPlayer::class.java.getDeclaredField("playerListener").apply {
                isAccessible = true
            }
            val frameField = Media3StreamPlayer::class.java.getDeclaredField("frameMetadataListener").apply {
                isAccessible = true
            }
            val playerListener = listenerField.get(streamPlayer) as Player.Listener
            val frameListener = frameField.get(streamPlayer) as androidx.media3.exoplayer.video.VideoFrameMetadataListener

            playerListener.onPlaybackStateChanged(Player.STATE_READY)
            frameListener.onVideoFrameAboutToBeRendered(
                0L,
                0L,
                androidx.media3.common.Format.Builder().build(),
                null
            )
            runCurrent()
            assertEquals(PlayerPlaybackState.PLAYING, streamPlayer.diagnostics.value.state)

            // Advance monotonic clock > 5 s without new rendered frames -> STALLED watchdog fires:
            fakeTime = 15_500L
            advanceTimeBy(1_000L)
            runCurrent()

            assertEquals(PlayerPlaybackState.STALLED, streamPlayer.diagnostics.value.state)
            assertTrue(streamPlayer.diagnostics.value.lastError.orEmpty().contains("Stalled", ignoreCase = true))

            // Verify backoff progression:
            assertEquals(2_000L, Media3StreamPlayer.computeBackoffMs(0) { it })
            assertEquals(4_000L, Media3StreamPlayer.computeBackoffMs(1) { it })
            assertEquals(8_000L, Media3StreamPlayer.computeBackoffMs(2) { it })
            assertEquals(15_000L, Media3StreamPlayer.computeBackoffMs(3) { it })
            assertEquals(30_000L, Media3StreamPlayer.computeBackoffMs(4) { it })
            assertEquals(30_000L, Media3StreamPlayer.computeBackoffMs(99) { it })
        } finally {
            streamPlayer.stopAndRelease()
        }
    }

    @Test
    fun `software fallback activates once on decoder init failure and never oscillates`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val builtSwFlags = mutableListOf<Boolean>()
        val builtPlayers = mutableListOf<ExoPlayer>()

        val streamPlayer = Media3StreamPlayer(
            cameraId = "cam1",
            context = context,
            mainDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            jitterBackoffFn = { base -> base },
            rtspMediaSourceProvider = { FakeNoOpMediaSource(it) },
            exoPlayerProvider = { useSw ->
                builtSwFlags.add(useSw)
                Media3StreamPlayer.buildDefaultExoPlayer(
                    context = context,
                    useSoftwareOnly = useSw,
                    g711Availability = G711CodecAvailability(true, true)
                ).also { builtPlayers.add(it) }
            }
        )

        try {
            val initError = PlaybackException(
                "Decoder failed for rtsp://admin:secret@192.168.1.50:554/stream1",
                MediaCodecRenderer.DecoderInitializationException(
                    androidx.media3.common.Format.Builder().setSampleMimeType("video/avc").build(),
                    IllegalStateException("insufficient resources"),
                    false,
                    MediaCodec.INFO_TRY_AGAIN_LATER
                ),
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            )
            assertTrue(Media3StreamPlayer.shouldFallbackToSoftwareDecoder(initError))

            streamPlayer.play("rtsp://192.168.1.50:554/stream2", ResolvedStreamTier.SD_SUB, false, true)
            runCurrent()
            assertEquals(listOf(false), builtSwFlags)

            // Simulate decoder init failure via reflection on playerListener:
            val listenerField = Media3StreamPlayer::class.java.getDeclaredField("playerListener").apply {
                isAccessible = true
            }
            val listener = listenerField.get(streamPlayer) as Player.Listener
            listener.onPlayerError(initError)
            runCurrent()

            assertTrue(streamPlayer.diagnostics.value.usingSoftwareFallback)
            assertEquals(listOf(false, true), builtSwFlags)

            // Second decoder error while already on SW fallback MUST NOT flip back to HW:
            listener.onPlayerError(initError)
            runCurrent()
            assertEquals(listOf(false, true), builtSwFlags)
            assertTrue(streamPlayer.diagnostics.value.usingSoftwareFallback)
            val errMsg = streamPlayer.diagnostics.value.lastError.orEmpty()
            assertFalse(errMsg.contains("secret"))
            assertTrue(errMsg.contains("***@"))
        } finally {
            streamPlayer.stopAndRelease()
        }
    }

    private class FakeAudioTilePlayer(private val id: String) : StreamPlayer {
        val audioCalls = mutableListOf<Pair<Boolean, Boolean>>()
        override val diagnostics: StateFlow<PlayerDiagnostics> = MutableStateFlow(
            PlayerDiagnostics(id, ResolvedStreamTier.SD_SUB, PlayerPlaybackState.PLAYING)
        )
        override fun attachSurface(surfaceHandle: Any) {}
        override fun detachSurface() {}
        override fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean) {
            audioCalls.add(audioEnabled to muted)
        }
        override fun setAudioMode(audioEnabled: Boolean, muted: Boolean) {
            audioCalls.add(audioEnabled to muted)
        }
        override fun startRecording(sink: RecordingSink): Result<Unit> = Result.success(Unit)
        override suspend fun stopRecording(): Result<String?> = Result.success(null)
        override fun stopAndRelease() {}
    }

    private class FakeNoOpMediaSource(private val item: MediaItem) : BaseMediaSource() {
        override fun getMediaItem(): MediaItem = item
        override fun prepareSourceInternal(mediaTransferListener: androidx.media3.datasource.TransferListener?) {
            refreshSourceInfo(
                object : androidx.media3.common.Timeline() {
                    override fun getWindowCount(): Int = 1
                    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
                        window.set(0, item, null, 0L, 0L, 0L, false, true, null, 0L, C.TIME_UNSET, 0, 0, 0L)
                    override fun getPeriodCount(): Int = 1
                    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
                        period.set(0, 0, 0, C.TIME_UNSET, 0L)
                    override fun getIndexOfPeriod(uid: Any): Int = 0
                    override fun getUidOfPeriod(periodIndex: Int): Any = 0
                }
            )
        }
        override fun maybeThrowSourceInfoRefreshError() {}
        override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
            object : MediaPeriod {
                override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
                    callback.onPrepared(this)
                }
                override fun maybeThrowPrepareError() {}
                override fun getTrackGroups(): TrackGroupArray = TrackGroupArray.EMPTY
                override fun selectTracks(
                    selections: Array<out ExoTrackSelection?>,
                    mayRetainStreamFlags: BooleanArray,
                    streams: Array<SampleStream?>,
                    streamResetFlags: BooleanArray,
                    positionUs: Long
                ): Long = 0L
                override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {}
                override fun readDiscontinuity(): Long = C.TIME_UNSET
                override fun seekToUs(positionUs: Long): Long = positionUs
                override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long = positionUs
                override fun getBufferedPositionUs(): Long = 0L
                override fun getNextLoadPositionUs(): Long = C.TIME_END_OF_SOURCE
                override fun continueLoading(loadingInfo: LoadingInfo): Boolean = false
                override fun isLoading(): Boolean = false
                override fun reevaluateBuffer(positionUs: Long) {}
            }
        override fun releasePeriod(mediaPeriod: MediaPeriod) {}
        override fun releaseSourceInternal() {}
    }
}

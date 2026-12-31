/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.content.Context
import android.media.MediaCodec
import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LogSanitizer
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.core.streaming.RecordingSink
import com.babycam.core.streaming.StreamPlayer
import com.babycam.core.streaming.StreamPlayerFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Software-only [MediaCodecSelector] used when hardware decoder instances are exhausted
 * (`ERROR_INSUFFICIENT_RESOURCE`).
 */
@OptIn(UnstableApi::class)
object SoftwareOnlyMediaCodecSelector : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean
    ): List<MediaCodecInfo> {
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder
        )
        val software = all.filter { it.softwareOnly || !it.hardwareAccelerated }
        return if (software.isNotEmpty()) {
            software
        } else {
            MediaCodecSelector.PREFER_SOFTWARE.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
        }
    }
}

/**
 * Builds a [DefaultRenderersFactory] with `setEnableDecoderFallback(true)`, optional software
 * [MediaCodecSelector], and strictly gated [G711FallbackAudioRenderer] (instantiated ONLY when
 * [G711CodecAvailability.needsAnyFallback] is true).
 */
@OptIn(UnstableApi::class)
class BabyCamRenderersFactory(
    context: Context,
    private val useSoftwareOnlySelector: Boolean,
    private val g711Availability: G711CodecAvailability = G711SupportDetector.inspectPlatformCodecs()
) : DefaultRenderersFactory(context) {

    init {
        setEnableDecoderFallback(true)
        if (useSoftwareOnlySelector) {
            setMediaCodecSelector(SoftwareOnlyMediaCodecSelector)
        }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out
        )
        if (g711Availability.needsAnyFallback) {
            out.add(
                G711FallbackAudioRenderer(
                    availability = g711Availability,
                    eventHandler = eventHandler,
                    eventListener = eventListener,
                    audioSink = audioSink
                )
            )
        }
    }
}

/**
 * Media3-backed [StreamPlayer] implementing:
 * - Forced RTP-over-TCP (`RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(7_000L)`)
 *   with [TapoSdpSanitizingSocketFactory]
 * - `DefaultLoadControl(500, 1500, 200, 400)`
 * - `handleAudioFocus = false`
 * - `DefaultRenderersFactory.setEnableDecoderFallback(true)` + oscillation-guarded software
 *   [MediaCodecSelector] fallback on `ERROR_INSUFFICIENT_RESOURCE`
 * - Serialized `TEARDOWN` (`stop()`) + `300 ms` settle before `SETUP` on tier switch
 * - `VideoFrameMetadataListener` `> 5 s` frozen-frame stall watchdog + jittered reconnect backoff
 *   (`2s -> 4s -> 8s -> 15s -> 30s`)
 * - [TextureView] / [SurfaceView] / [Surface] attachment & [RecordingTeeMediaSource] MP4 tee
 */
@OptIn(UnstableApi::class)
class Media3StreamPlayer(
    private val cameraId: String,
    private val context: Context,
    private val audioFocusController: AudioFocusController = AudioFocusController(),
    private val monotonicClock: MonotonicClock = DefaultMonotonicClock,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val tierSwitchSettleMs: Long = DEFAULT_TIER_SWITCH_SETTLE_MS,
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
    private val stallPollIntervalMs: Long = DEFAULT_STALL_POLL_INTERVAL_MS,
    private val jitterBackoffFn: (Long) -> Long = ::defaultJitterMs,
    private val g711AvailabilityProvider: () -> G711CodecAvailability = {
        G711SupportDetector.inspectPlatformCodecs()
    },
    private val lanPolicy: LanPolicy = LanPolicy(),
    private val rtspMediaSourceProvider: (MediaItem) -> MediaSource = { item ->
        defaultRtspMediaSource(item, lanPolicy)
    },
    private val exoPlayerProvider: ((useSoftwareOnly: Boolean) -> ExoPlayer)? = null
) : StreamPlayer {

    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val _diagnostics = MutableStateFlow(
        PlayerDiagnostics(
            cameraId = cameraId,
            activeTier = ResolvedStreamTier.SD_SUB,
            state = PlayerPlaybackState.IDLE
        )
    )
    override val diagnostics: StateFlow<PlayerDiagnostics> = _diagnostics.asStateFlow()

    private var player: ExoPlayer? = null
    private var teeSource: RecordingTeeMediaSource? = null
    private var attachedSurface: Any? = null

    private var currentUri: String? = null
    private var currentTier: ResolvedStreamTier = ResolvedStreamTier.SD_SUB
    private var currentAudioEnabled: Boolean = false
    private var currentMuted: Boolean = true
    private var usingSoftwareFallback: Boolean = false
    private var hasPlayedOnce: Boolean = false
    private var stopPrepared: Boolean = false
    private var released: Boolean = false

    private var playStartElapsedMs: Long = 0L
    private var reconnectAttempt: Int = 0
    private var playSetupJob: Job? = null
    private var reconnectJob: Job? = null
    private var stallWatchdogJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (released) return
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _diagnostics.update { current ->
                        val nextState = if (current.state == PlayerPlaybackState.RECOVERING ||
                            current.state == PlayerPlaybackState.STALLED
                        ) {
                            current.state
                        } else {
                            PlayerPlaybackState.BUFFERING
                        }
                        current.copy(state = nextState)
                    }
                }
                Player.STATE_READY -> {
                    val activePlayer = player ?: return
                    if (activePlayer.playWhenReady) {
                        reconnectAttempt = 0
                        val nowMono = monotonicClock.elapsedRealtimeMs()
                        if (playStartElapsedMs == 0L) playStartElapsedMs = nowMono
                        _diagnostics.update { current ->
                            current.copy(
                                state = PlayerPlaybackState.PLAYING,
                                lastError = null,
                                lastRenderedFrameElapsedMs = if (current.lastRenderedFrameElapsedMs == 0L) {
                                    nowMono
                                } else {
                                    current.lastRenderedFrameElapsedMs
                                }
                            )
                        }
                        startStallWatchdog()
                    }
                }
                Player.STATE_ENDED -> {
                    scheduleReconnect("RTSP stream ended unexpectedly")
                }
                Player.STATE_IDLE -> {
                    // Handled explicitly on stop/teardown/error.
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (released) return
            _diagnostics.update {
                it.copy(
                    videoWidth = videoSize.width,
                    videoHeight = videoSize.height
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (released) return
            if (shouldFallbackToSoftwareDecoder(error) && !usingSoftwareFallback) {
                usingSoftwareFallback = true
                _diagnostics.update {
                    it.copy(
                        usingSoftwareFallback = true,
                        state = PlayerPlaybackState.RECOVERING,
                        lastError = "Switching to software video decoder"
                    )
                }
                rebuildPlayerForSoftwareFallback()
                return
            }

            val rawMessage = listOfNotNull(
                error.message?.takeIf { it.isNotBlank() },
                error.cause?.message?.takeIf { it.isNotBlank() }
                    ?: error.cause?.javaClass?.simpleName?.takeIf { it.isNotBlank() }
            ).distinct().joinToString(": ").ifEmpty { "Playback error (${error.errorCodeName})" }
            val redacted = LogSanitizer.redact(rawMessage)
            val diagnosticMessage = if (redacted.contains("401")) {
                "Auth failed or camera RTSP stream limit reached — close other live views ($redacted)"
            } else {
                redacted
            }
            scheduleReconnect(diagnosticMessage)
        }
    }

    private val frameMetadataListener = VideoFrameMetadataListener { _, _, _, _ ->
        if (released) return@VideoFrameMetadataListener
        val nowMono = monotonicClock.elapsedRealtimeMs()
        reconnectAttempt = 0
        _diagnostics.update { current ->
            val nextState = if (current.state == PlayerPlaybackState.STALLED ||
                current.state == PlayerPlaybackState.RECOVERING ||
                current.state == PlayerPlaybackState.BUFFERING
            ) {
                PlayerPlaybackState.PLAYING
            } else {
                current.state
            }
            current.copy(
                state = nextState,
                lastRenderedFrameElapsedMs = nowMono,
                lastError = if (nextState == PlayerPlaybackState.PLAYING) null else current.lastError
            )
        }
    }

    override fun attachSurface(surfaceHandle: Any) {
        if (released) return
        attachedSurface = surfaceHandle
        player?.let { bindSurface(it, surfaceHandle) }
    }

    override fun detachSurface() {
        val previous = attachedSurface
        attachedSurface = null
        val activePlayer = player ?: return
        unbindSurface(activePlayer, previous)
    }

    override fun play(
        uri: String,
        tier: ResolvedStreamTier,
        audioEnabled: Boolean,
        muted: Boolean
    ) {
        if (released) return
        val needsTeardown = hasPlayedOnce && (currentUri != uri || currentTier != tier)
        currentUri = uri
        currentTier = tier
        currentAudioEnabled = audioEnabled
        currentMuted = muted

        val existingPlayer = player
        if (existingPlayer != null) {
            audioFocusController.applyToPlayer(existingPlayer, audioEnabled, muted)
            if (!needsTeardown && hasPlayedOnce && existingPlayer.playbackState != Player.STATE_IDLE) {
                _diagnostics.update {
                    it.copy(
                        activeTier = tier,
                        isMuted = muted
                    )
                }
                return
            }
        }

        reconnectJob?.cancel()
        stallWatchdogJob?.cancel()
        playSetupJob?.cancel()

        playSetupJob = scope.launch {
            if (player == null && exoPlayerProvider == null && G711SupportDetector.cachedOrNull() == null) {
                G711SupportDetector.prewarm(ioDispatcher)
            }
            if (released || !isActive) return@launch

            val activePlayer = ensurePlayer(useSoftwareOnly = usingSoftwareFallback)
            audioFocusController.applyToPlayer(activePlayer, audioEnabled, muted)

            if (needsTeardown) {
                // Serialized TEARDOWN + 300 ms settle before SETUP on tier/URI switch (Tapo 2-session guard).
                audioFocusController.applyToPlayer(activePlayer, audioEnabled = false, muted = true)
                activePlayer.stop()
                _diagnostics.update {
                    it.copy(
                        activeTier = tier,
                        state = PlayerPlaybackState.CONNECTING,
                        isMuted = true,
                        lastError = null
                    )
                }
                if (tierSwitchSettleMs > 0L) {
                    delay(tierSwitchSettleMs)
                }
            } else {
                _diagnostics.update {
                    it.copy(
                        activeTier = tier,
                        state = PlayerPlaybackState.CONNECTING,
                        isMuted = muted,
                        lastError = null
                    )
                }
            }

            if (released || !isActive) return@launch
            prepareAndStartPlayback(activePlayer, uri, audioEnabled, muted)
        }
    }

    override fun setAudioMode(audioEnabled: Boolean, muted: Boolean) {
        if (released) return
        currentAudioEnabled = audioEnabled
        currentMuted = muted
        player?.let { audioFocusController.applyToPlayer(it, audioEnabled, muted) }
        _diagnostics.update { it.copy(isMuted = muted) }
    }

    override fun startRecording(sink: RecordingSink): Result<Unit> {
        if (released) {
            return Result.failure(IllegalStateException("StreamPlayer is released"))
        }
        val activeTee = teeSource
            ?: return Result.failure(IllegalStateException("Stream is not active"))

        val result = activeTee.startRecording(
            sink = sink,
            onWaitingForKeyframeChanged = { waiting ->
                _diagnostics.update { it.copy(isWaitingForKeyframe = waiting) }
            },
            onError = { err ->
                val safeMsg = LogSanitizer.redact(err.message ?: "Recording error")
                _diagnostics.update {
                    it.copy(
                        isRecording = false,
                        isWaitingForKeyframe = false,
                        lastError = safeMsg
                    )
                }
            }
        )
        if (result.isSuccess) {
            _diagnostics.update {
                it.copy(
                    isRecording = true,
                    isWaitingForKeyframe = true
                )
            }
        }
        return result
    }

    override suspend fun stopRecording(): Result<String?> {
        val activeTee = teeSource ?: return Result.success(null)
        val result = activeTee.stopRecording()
        _diagnostics.update {
            it.copy(
                isRecording = false,
                isWaitingForKeyframe = false
            )
        }
        return result
    }

    /**
     * Issues non-blocking teardown preparation (`mute` + surface unbind + listener removal +
     * `ExoPlayer.stop()`) so multiple players can begin shutting down concurrently on their
     * internal playback threads before blocking `release()` calls execute.
     */
    internal fun prepareStopForRelease() {
        if (released || stopPrepared) return
        stopPrepared = true
        playSetupJob?.cancel()
        reconnectJob?.cancel()
        stallWatchdogJob?.cancel()

        val previousSurface = attachedSurface
        attachedSurface = null
        player?.let { activePlayer ->
            audioFocusController.applyToPlayer(activePlayer, audioEnabled = false, muted = true)
            unbindSurface(activePlayer, previousSurface)
            activePlayer.clearVideoFrameMetadataListener(frameMetadataListener)
            activePlayer.removeListener(playerListener)
            activePlayer.stop()
        }
        _diagnostics.update {
            it.copy(
                state = PlayerPlaybackState.STOPPED,
                isMuted = true
            )
        }
    }

    override fun stopAndRelease() {
        if (released) return
        prepareStopForRelease()
        released = true

        player?.release()
        player = null
        teeSource = null
        _diagnostics.update {
            it.copy(
                state = PlayerPlaybackState.STOPPED,
                isMuted = true,
                isRecording = false,
                isWaitingForKeyframe = false
            )
        }
        scope.cancel()
    }

    private fun ensurePlayer(useSoftwareOnly: Boolean): ExoPlayer {
        player?.let { return it }
        val created = exoPlayerProvider?.invoke(useSoftwareOnly)
            ?: buildDefaultExoPlayer(
                context = context,
                useSoftwareOnly = useSoftwareOnly,
                g711Availability = g711AvailabilityProvider()
            )
        created.addListener(playerListener)
        created.setVideoFrameMetadataListener(frameMetadataListener)
        attachedSurface?.let { bindSurface(created, it) }
        player = created
        return created
    }

    private fun prepareAndStartPlayback(
        activePlayer: ExoPlayer,
        uri: String,
        audioEnabled: Boolean,
        muted: Boolean
    ) {
        val mediaItem = MediaItem.fromUri(uri)
        val rtspSource = rtspMediaSourceProvider(mediaItem)
        val wrapped = RecordingTeeMediaSource(
            childMediaSource = rtspSource,
            ioDispatcher = ioDispatcher
        )
        teeSource = wrapped
        hasPlayedOnce = true
        playStartElapsedMs = monotonicClock.elapsedRealtimeMs()

        audioFocusController.applyToPlayer(activePlayer, audioEnabled, muted)
        activePlayer.setMediaSource(wrapped)
        activePlayer.prepare()
        activePlayer.playWhenReady = true
        _diagnostics.update {
            it.copy(
                isMuted = muted,
                lastRenderedFrameElapsedMs = playStartElapsedMs
            )
        }
        startStallWatchdog()
    }

    private fun rebuildPlayerForSoftwareFallback() {
        val uri = currentUri ?: return
        val tier = currentTier
        val audioEnabled = currentAudioEnabled
        val muted = currentMuted

        stallWatchdogJob?.cancel()
        reconnectJob?.cancel()
        playSetupJob?.cancel()

        val oldPlayer = player
        player = null
        if (oldPlayer != null) {
            unbindSurface(oldPlayer, attachedSurface)
            oldPlayer.clearVideoFrameMetadataListener(frameMetadataListener)
            oldPlayer.removeListener(playerListener)
            oldPlayer.stop()
            oldPlayer.release()
        }

        val swPlayer = ensurePlayer(useSoftwareOnly = true)
        prepareAndStartPlayback(swPlayer, uri, audioEnabled, muted)
        _diagnostics.update {
            it.copy(
                activeTier = tier,
                usingSoftwareFallback = true,
                state = PlayerPlaybackState.CONNECTING
            )
        }
    }

    private fun startStallWatchdog() {
        stallWatchdogJob?.cancel()
        stallWatchdogJob = scope.launch {
            while (isActive && !released) {
                delay(stallPollIntervalMs)
                val diag = _diagnostics.value
                if (diag.state == PlayerPlaybackState.PLAYING) {
                    val lastFrameMs = diag.lastRenderedFrameElapsedMs
                    val nowMs = monotonicClock.elapsedRealtimeMs()
                    if (lastFrameMs > 0L && nowMs - lastFrameMs > stallTimeoutMs) {
                        onStallDetected()
                        break
                    }
                }
            }
        }
    }

    private fun onStallDetected() {
        if (released) return
        _diagnostics.update {
            it.copy(
                state = PlayerPlaybackState.STALLED,
                lastError = "Stream stalled (>5 s without new frame)"
            )
        }
        scheduleReconnect("Stream stalled (>5 s without new frame)", preserveStalledState = true)
    }

    private fun scheduleReconnect(reason: String, preserveStalledState: Boolean = false) {
        if (released) return
        val uri = currentUri ?: return
        reconnectJob?.cancel()
        stallWatchdogJob?.cancel()

        val delayMs = computeBackoffMs(reconnectAttempt, jitterBackoffFn)
        reconnectAttempt++

        _diagnostics.update {
            it.copy(
                state = if (preserveStalledState) PlayerPlaybackState.STALLED else PlayerPlaybackState.RECOVERING,
                lastError = LogSanitizer.redact(reason)
            )
        }

        reconnectJob = scope.launch {
            val activePlayer = player ?: return@launch
            activePlayer.stop()
            delay(delayMs)
            if (released || !isActive) return@launch
            _diagnostics.update {
                it.copy(
                    state = PlayerPlaybackState.CONNECTING
                )
            }
            prepareAndStartPlayback(activePlayer, uri, currentAudioEnabled, currentMuted)
        }
    }

    private fun bindSurface(activePlayer: ExoPlayer, surfaceHandle: Any) {
        when (surfaceHandle) {
            is TextureView -> activePlayer.setVideoTextureView(surfaceHandle)
            is SurfaceView -> activePlayer.setVideoSurfaceView(surfaceHandle)
            is Surface -> activePlayer.setVideoSurface(surfaceHandle)
        }
    }

    private fun unbindSurface(activePlayer: ExoPlayer, previousSurface: Any?) {
        when (previousSurface) {
            is TextureView -> activePlayer.clearVideoTextureView(previousSurface)
            is SurfaceView -> activePlayer.clearVideoSurfaceView(previousSurface)
            is Surface -> activePlayer.clearVideoSurface(previousSurface)
            else -> activePlayer.clearVideoSurface()
        }
    }

    companion object {
        const val RTSP_TIMEOUT_MS = 7_000L
        const val LOAD_CONTROL_MIN_BUFFER_MS = 500
        const val LOAD_CONTROL_MAX_BUFFER_MS = 1_500
        const val LOAD_CONTROL_BUFFER_FOR_PLAYBACK_MS = 200
        const val LOAD_CONTROL_BUFFER_FOR_REBUFFER_MS = 400
        const val DEFAULT_TIER_SWITCH_SETTLE_MS = 300L
        const val DEFAULT_STALL_TIMEOUT_MS = 5_000L
        const val DEFAULT_STALL_POLL_INTERVAL_MS = 1_000L

        private val BACKOFF_STEPS_MS = longArrayOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L)

        fun buildDefaultLoadControl(): DefaultLoadControl =
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    LOAD_CONTROL_MIN_BUFFER_MS,
                    LOAD_CONTROL_MAX_BUFFER_MS,
                    LOAD_CONTROL_BUFFER_FOR_PLAYBACK_MS,
                    LOAD_CONTROL_BUFFER_FOR_REBUFFER_MS
                )
                .build()

        fun buildDefaultRtspMediaSourceFactory(lanPolicy: LanPolicy = LanPolicy()): RtspMediaSource.Factory =
            RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .setTimeoutMs(RTSP_TIMEOUT_MS)
                .setSocketFactory(TapoSdpSanitizingSocketFactory(lanPolicy = lanPolicy))

        fun defaultRtspMediaSource(mediaItem: MediaItem, lanPolicy: LanPolicy = LanPolicy()): MediaSource =
            buildDefaultRtspMediaSourceFactory(lanPolicy).createMediaSource(mediaItem)

        fun buildDefaultExoPlayer(
            context: Context,
            useSoftwareOnly: Boolean,
            g711Availability: G711CodecAvailability = G711SupportDetector.inspectPlatformCodecs()
        ): ExoPlayer {
            val renderersFactory = BabyCamRenderersFactory(
                context = context,
                useSoftwareOnlySelector = useSoftwareOnly,
                g711Availability = g711Availability
            )
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            return ExoPlayer.Builder(context, renderersFactory)
                .setLoadControl(buildDefaultLoadControl())
                .build()
                .apply {
                    setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
                }
        }

        internal fun computeBackoffMs(
            attempt: Int,
            jitterFn: (Long) -> Long = ::defaultJitterMs
        ): Long {
            val base = BACKOFF_STEPS_MS[attempt.coerceIn(0, BACKOFF_STEPS_MS.lastIndex)]
            return jitterFn(base).coerceIn(1_000L, 30_000L)
        }

        internal fun defaultJitterMs(baseMs: Long): Long {
            val spread = (baseMs * 0.2).toLong().coerceAtLeast(1L)
            val delta = Random.nextLong(-spread, spread + 1)
            return (baseMs + delta).coerceIn(1_000L, 30_000L)
        }

        internal fun shouldFallbackToSoftwareDecoder(error: PlaybackException): Boolean {
            var cause: Throwable? = error
            while (cause != null) {
                if (cause is MediaCodec.CodecException) {
                    if (cause.errorCode == MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE ||
                        !cause.isRecoverable
                    ) {
                        return true
                    }
                }
                if (cause is MediaCodecRenderer.DecoderInitializationException) {
                    return true
                }
                cause = cause.cause
            }
            return error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
        }
    }
}

private object DefaultMonotonicClock : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}

class Media3StreamPlayerFactory(
    private val context: Context,
    private val audioFocusController: AudioFocusController = AudioFocusController(),
    private val monotonicClock: MonotonicClock = DefaultMonotonicClock,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val lanPolicy: LanPolicy = LanPolicy()
) : StreamPlayerFactory {
    override fun create(cameraId: String): StreamPlayer = Media3StreamPlayer(
        cameraId = cameraId,
        context = context.applicationContext,
        audioFocusController = audioFocusController,
        monotonicClock = monotonicClock,
        mainDispatcher = mainDispatcher,
        ioDispatcher = ioDispatcher,
        lanPolicy = lanPolicy
    )
}

/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.os.Looper
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.StreamQualityMode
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages `1..N` active [StreamPlayer] instances on [mainDispatcher] with:
 * - `75 ms` staggered startup for simultaneous split-screen tiles
 * - `AUTO` (SD split / HD fullscreen) quality resolution
 * - Active recording tier lock (`isTierLocked`) across layout changes
 * - Synchronous [muteAll] and ordered [stopAndReleaseAll]
 * - Single-`AudioTrack` enforcement via [AudioFocusController]
 */
class RtspStreamManager(
    private val playerFactory: StreamPlayerFactory,
    private val audioFocusController: AudioFocusController,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val lanPolicy: LanPolicy = LanPolicy(),
    private val startupStaggerMs: Long = DEFAULT_STARTUP_STAGGER_MS
) {
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val reconcileMutex = Mutex()

    private val players = ConcurrentHashMap<String, StreamPlayer>()
    private val diagnosticJobs = ConcurrentHashMap<String, Job>()
    private val surfaces = ConcurrentHashMap<String, Any>()
    private val lockedTierByCamera = ConcurrentHashMap<String, ResolvedStreamTier>()
    private val lastPlaybackRequest = ConcurrentHashMap<String, PlaybackRequest>()
    private val brokenSubStreamCameras = ConcurrentHashMap.newKeySet<String>()
    private val mainFallbackUriByCamera = ConcurrentHashMap<String, String>()

    private val _diagnosticsByCamera = MutableStateFlow<Map<String, PlayerDiagnostics>>(emptyMap())
    val diagnosticsByCamera: StateFlow<Map<String, PlayerDiagnostics>> = _diagnosticsByCamera.asStateFlow()

    @Volatile
    private var lastActiveAudioCameraId: String? = null

    @Volatile
    private var lastIsMuted: Boolean = true

    fun isTierLocked(cameraId: String): Boolean = lockedTierByCamera.containsKey(cameraId)

    fun attachSurface(cameraId: String, surfaceHandle: Any) {
        surfaces[cameraId] = surfaceHandle
        val player = players[cameraId] ?: return
        runOnPlayerThread(player) {
            player.attachSurface(surfaceHandle)
        }
    }

    fun detachSurface(cameraId: String, surfaceHandle: Any? = null) {
        if (surfaceHandle != null) {
            if (surfaces[cameraId] !== surfaceHandle) return
            surfaces.remove(cameraId, surfaceHandle)
        } else {
            surfaces.remove(cameraId)
        }
        val player = players[cameraId] ?: return
        runOnPlayerThread(player) {
            if (surfaceHandle == null || surfaces[cameraId] == null) {
                player.detachSurface()
            }
        }
    }

    fun retryTile(cameraId: String) {
        val player = players[cameraId] ?: return
        val lastRequest = lastPlaybackRequest[cameraId] ?: return
        val policy = audioFocusController.computeAssignments(
            cameraIds = players.keys,
            activeAudioCameraId = lastActiveAudioCameraId,
            isMuted = lastIsMuted,
            recordingCameraIds = lockedTierByCamera.keys
        )[cameraId] ?: AudioTilePolicy(audioTrackEnabled = false, muted = true)

        runOnPlayerThread(player) {
            player.play(
                uri = lastRequest.signedUri,
                tier = lastRequest.tier,
                audioEnabled = policy.audioTrackEnabled,
                muted = policy.muted
            )
        }
    }

    suspend fun reconcileStreams(
        shouldStream: Boolean,
        visibleCameraIds: List<String>,
        cameras: List<CameraConfig>,
        passwords: Map<String, String>,
        qualityOverrides: Map<String, StreamQualityMode>,
        layoutModeIsFullscreen: Boolean,
        activeAudioCameraId: String?,
        isMuted: Boolean
    ) {
        if (shouldStream && visibleCameraIds.isNotEmpty() && G711SupportDetector.cachedOrNull() == null) {
            G711SupportDetector.prewarm()
        }
        reconcileMutex.withLock {
            withContext(mainDispatcher) {
                lastActiveAudioCameraId = activeAudioCameraId
                lastIsMuted = isMuted

                if (!shouldStream || visibleCameraIds.isEmpty()) {
                    stopAndReleaseAllInternal()
                    return@withContext
                }

                val cameraById = cameras.associateBy { it.id }
                val desiredIds = visibleCameraIds.filter { id ->
                    cameraById[id]?.enabled == true
                }
                val desiredSet = desiredIds.toSet()

                // Stop any existing players no longer visible or disabled.
                val toRemove = players.keys.filter { it !in desiredSet }
                for (cameraId in toRemove) {
                    releaseSinglePlayerInternal(cameraId)
                }

                val recordingIds = lockedTierByCamera.keys.toSet()
                val audioAssignments = audioFocusController.computeAssignments(
                    cameraIds = desiredIds,
                    activeAudioCameraId = activeAudioCameraId,
                    isMuted = isMuted,
                    recordingCameraIds = recordingIds
                )

                var startedNewCount = 0
                for (cameraId in desiredIds) {
                    val camera = cameraById[cameraId] ?: continue
                    val resolvedTier = resolveTier(
                        cameraId = cameraId,
                        override = qualityOverrides[cameraId] ?: StreamQualityMode.AUTO,
                        layoutModeIsFullscreen = layoutModeIsFullscreen
                    )
                    val targetTier = if (
                        resolvedTier == ResolvedStreamTier.SD_SUB &&
                        cameraId in brokenSubStreamCameras &&
                        camera.mainStreamUri.isNotBlank()
                    ) {
                        ResolvedStreamTier.HD_MAIN
                    } else {
                        resolvedTier
                    }
                    val baseUri = when (targetTier) {
                        ResolvedStreamTier.HD_MAIN -> camera.mainStreamUri.ifBlank { camera.subStreamUri }
                        ResolvedStreamTier.SD_SUB -> camera.subStreamUri.ifBlank { camera.mainStreamUri }
                    }
                    val password = passwords[cameraId].orEmpty()
                    if (camera.mainStreamUri.isNotBlank() && camera.mainStreamUri != camera.subStreamUri) {
                        RtspUriSigner.sign(
                            baseUri = camera.mainStreamUri,
                            username = camera.username,
                            password = password,
                            lanPolicy = lanPolicy
                        ).getOrNull()?.let { signedMain ->
                            mainFallbackUriByCamera[cameraId] = signedMain
                        }
                    } else {
                        mainFallbackUriByCamera.remove(cameraId)
                    }
                    val signedUriResult = RtspUriSigner.sign(
                        baseUri = baseUri,
                        username = camera.username,
                        password = password,
                        lanPolicy = lanPolicy
                    )
                    if (signedUriResult.isFailure) {
                        val safeErr = LogSanitizer.redact(
                            signedUriResult.exceptionOrNull()?.message ?: "Invalid RTSP URI"
                        )
                        _diagnosticsByCamera.update { current ->
                            current + (cameraId to PlayerDiagnostics(
                                cameraId = cameraId,
                                activeTier = targetTier,
                                state = PlayerPlaybackState.ERROR,
                                isMuted = true,
                                lastError = safeErr
                            ))
                        }
                        continue
                    }

                    val signedUri = signedUriResult.getOrThrow()
                    val audioPolicy = audioAssignments[cameraId]
                        ?: AudioTilePolicy(audioTrackEnabled = false, muted = true)

                    val existingPlayer = players[cameraId]
                    if (existingPlayer == null) {
                        if (startedNewCount > 0 && startupStaggerMs > 0L) {
                            delay(startupStaggerMs)
                        }
                        val created = playerFactory.create(cameraId)
                        players[cameraId] = created
                        surfaces[cameraId]?.let { created.attachSurface(it) }
                        diagnosticJobs[cameraId] = scope.launch {
                            created.diagnostics.collect { diag ->
                                _diagnosticsByCamera.update { current ->
                                    if (players[cameraId] === created) {
                                        current + (cameraId to diag)
                                    } else {
                                        current
                                    }
                                }
                                maybeFallbackBrokenSubStream(cameraId, created, diag)
                            }
                        }
                        val request = PlaybackRequest(signedUri = signedUri, tier = targetTier)
                        lastPlaybackRequest[cameraId] = request
                        created.play(
                            uri = signedUri,
                            tier = targetTier,
                            audioEnabled = audioPolicy.audioTrackEnabled,
                            muted = audioPolicy.muted
                        )
                        startedNewCount++
                    } else {
                        val previous = lastPlaybackRequest[cameraId]
                        if (previous == null || previous.signedUri != signedUri || previous.tier != targetTier) {
                            lastPlaybackRequest[cameraId] = PlaybackRequest(signedUri, targetTier)
                            existingPlayer.play(
                                uri = signedUri,
                                tier = targetTier,
                                audioEnabled = audioPolicy.audioTrackEnabled,
                                muted = audioPolicy.muted
                            )
                        } else {
                            existingPlayer.setAudioMode(
                                audioEnabled = audioPolicy.audioTrackEnabled,
                                muted = audioPolicy.muted
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Synchronous immediate mute of all active players (used on screen-off / backgrounding).
     */
    fun muteAll() {
        lastIsMuted = true
        val recordingIds = lockedTierByCamera.keys.toSet()
        for ((cameraId, player) in players) {
            val keepAudioTrackForRecording = cameraId in recordingIds
            runOnPlayerThread(player) {
                player.setAudioMode(
                    audioEnabled = keepAudioTrackForRecording,
                    muted = true
                )
            }
        }
        _diagnosticsByCamera.update { current ->
            current.mapValues { (_, diag) -> diag.copy(isMuted = true) }
        }
    }

    suspend fun stopAndReleaseAll() {
        muteAll()
        reconcileMutex.withLock {
            withContext(mainDispatcher) {
                stopAndReleaseAllInternal()
            }
        }
    }

    internal suspend fun startRecording(cameraId: String, sink: RecordingSink): Result<Unit> =
        withContext(mainDispatcher) {
            val player = players[cameraId]
                ?: return@withContext Result.failure(IllegalStateException("Camera $cameraId is not streaming"))
            val currentTier = _diagnosticsByCamera.value[cameraId]?.activeTier
                ?: lastPlaybackRequest[cameraId]?.tier
                ?: ResolvedStreamTier.SD_SUB
            lockedTierByCamera[cameraId] = currentTier

            val result = player.startRecording(sink)
            if (result.isFailure) {
                lockedTierByCamera.remove(cameraId)
                return@withContext result
            }

            audioFocusController.applyToPlayers(
                players = players,
                activeAudioCameraId = lastActiveAudioCameraId,
                isMuted = lastIsMuted,
                recordingCameraIds = lockedTierByCamera.keys
            )
            result
        }

    internal suspend fun stopRecording(cameraId: String): Result<String?> =
        withContext(mainDispatcher) {
            val player = players[cameraId]
            lockedTierByCamera.remove(cameraId)
            val result = player?.stopRecording() ?: Result.success(null)
            audioFocusController.applyToPlayers(
                players = players,
                activeAudioCameraId = lastActiveAudioCameraId,
                isMuted = lastIsMuted,
                recordingCameraIds = lockedTierByCamera.keys
            )
            result
        }

    internal fun activeRecordingCameraIds(): Set<String> = lockedTierByCamera.keys.toSet()

    private fun maybeFallbackBrokenSubStream(
        cameraId: String,
        player: StreamPlayer,
        diag: PlayerDiagnostics
    ) {
        if (players[cameraId] !== player) return
        if (diag.activeTier != ResolvedStreamTier.SD_SUB) return
        if (lockedTierByCamera.containsKey(cameraId)) return
        val err = diag.lastError ?: return
        val isUnsupportedSubError = err.contains("NullPointerException", ignoreCase = true) ||
            err.contains("Unexpected runtime error", ignoreCase = true) ||
            err.contains("Unsupported", ignoreCase = true) ||
            err.contains("ParserException", ignoreCase = true)
        if (!isUnsupportedSubError) return

        val fallbackMainUri = mainFallbackUriByCamera[cameraId] ?: return
        if (!brokenSubStreamCameras.add(cameraId)) return

        val audioPolicy = audioFocusController.computeAssignments(
            cameraIds = players.keys,
            activeAudioCameraId = lastActiveAudioCameraId,
            isMuted = lastIsMuted,
            recordingCameraIds = lockedTierByCamera.keys
        )[cameraId] ?: AudioTilePolicy(audioTrackEnabled = false, muted = true)

        lastPlaybackRequest[cameraId] = PlaybackRequest(
            signedUri = fallbackMainUri,
            tier = ResolvedStreamTier.HD_MAIN
        )
        runOnPlayerThread(player) {
            if (players[cameraId] === player) {
                player.play(
                    uri = fallbackMainUri,
                    tier = ResolvedStreamTier.HD_MAIN,
                    audioEnabled = audioPolicy.audioTrackEnabled,
                    muted = audioPolicy.muted
                )
            }
        }
    }

    private fun resolveTier(
        cameraId: String,
        override: StreamQualityMode,
        layoutModeIsFullscreen: Boolean
    ): ResolvedStreamTier {
        lockedTierByCamera[cameraId]?.let { return it }
        return when (override) {
            StreamQualityMode.AUTO -> if (layoutModeIsFullscreen) {
                ResolvedStreamTier.HD_MAIN
            } else {
                ResolvedStreamTier.SD_SUB
            }
            StreamQualityMode.FORCED_HD -> ResolvedStreamTier.HD_MAIN
            StreamQualityMode.FORCED_SD -> ResolvedStreamTier.SD_SUB
        }
    }

    private fun stopAndReleaseAllInternal() {
        val ids = players.keys.toList()
        val removedPlayers = ArrayList<StreamPlayer>(ids.size)
        // Pass 1: issue synchronous mute + non-blocking stop preparation across all active players
        // so internal playback threads tear down concurrently before blocking release() calls.
        for (cameraId in ids) {
            diagnosticJobs.remove(cameraId)?.cancel()
            lastPlaybackRequest.remove(cameraId)
            val wasRecording = lockedTierByCamera.remove(cameraId) != null
            val player = players.remove(cameraId) ?: continue
            player.setAudioMode(audioEnabled = wasRecording, muted = true)
            player.detachSurface()
            if (player is Media3StreamPlayer) {
                player.prepareStopForRelease()
            }
            removedPlayers.add(player)
        }
        // Pass 2: finalize release across all stopped players.
        for (player in removedPlayers) {
            player.stopAndRelease()
        }
        lockedTierByCamera.clear()
        _diagnosticsByCamera.value = emptyMap()
    }

    private fun releaseSinglePlayerInternal(cameraId: String) {
        diagnosticJobs.remove(cameraId)?.cancel()
        lastPlaybackRequest.remove(cameraId)
        lockedTierByCamera.remove(cameraId)
        val removed = players.remove(cameraId) ?: return
        removed.detachSurface()
        removed.stopAndRelease()
        _diagnosticsByCamera.update { current -> current - cameraId }
    }

    private fun runOnPlayerThread(player: StreamPlayer, block: () -> Unit) {
        val needsMainLooper = player is Media3StreamPlayer
        if (!needsMainLooper || Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            scope.launch(mainDispatcher) {
                block()
            }
        }
    }

    private data class PlaybackRequest(
        val signedUri: String,
        val tier: ResolvedStreamTier
    )

    companion object {
        const val DEFAULT_STARTUP_STAGGER_MS = 75L
    }
}

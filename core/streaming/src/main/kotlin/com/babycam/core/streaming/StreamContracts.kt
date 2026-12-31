/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming

import com.babycam.core.model.ResolvedStreamTier
import kotlinx.coroutines.flow.StateFlow

enum class PlayerPlaybackState {
    IDLE,
    CONNECTING,
    BUFFERING,
    PLAYING,
    STALLED,
    RECOVERING,
    ERROR,
    STOPPED
}

data class PlayerDiagnostics(
    val cameraId: String,
    val activeTier: ResolvedStreamTier,
    val state: PlayerPlaybackState,
    val usingSoftwareFallback: Boolean = false,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val isMuted: Boolean = true,
    val isRecording: Boolean = false,
    val isWaitingForKeyframe: Boolean = false,
    val lastRenderedFrameElapsedMs: Long = 0L,
    val lastError: String? = null
)

/** Abstraction over a Scoped Storage MediaStore ParcelFileDescriptor / FileChannel sink. */
interface RecordingSink : AutoCloseable {
    val displayName: String
    fun openFileDescriptor(): Any
    suspend fun markComplete()
    suspend fun abortAndDelete()
}

interface StreamPlayer {
    val diagnostics: StateFlow<PlayerDiagnostics>
    fun attachSurface(surfaceHandle: Any)
    fun detachSurface()
    fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean)
    fun setAudioMode(audioEnabled: Boolean, muted: Boolean)
    fun startRecording(sink: RecordingSink): Result<Unit>
    suspend fun stopRecording(): Result<String?>
    fun stopAndRelease()
}

interface StreamPlayerFactory {
    fun create(cameraId: String): StreamPlayer
}

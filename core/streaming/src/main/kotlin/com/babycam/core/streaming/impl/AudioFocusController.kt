/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import androidx.media3.common.C
import androidx.media3.common.Player
import com.babycam.core.streaming.StreamPlayer

data class AudioTilePolicy(
    val audioTrackEnabled: Boolean,
    val muted: Boolean
)

/**
 * Applies single-`AudioTrack` split-screen audio discipline using Media3's
 * `TrackSelectionParameters.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, ...)` and per-player
 * `volume` (`0.0f` / `1.0f`). Never touches `AudioManager.setStreamVolume()` (E6).
 */
class AudioFocusController {

    fun computeAssignments(
        cameraIds: Collection<String>,
        activeAudioCameraId: String?,
        isMuted: Boolean,
        recordingCameraIds: Set<String>
    ): Map<String, AudioTilePolicy> {
        val resolvedActiveId = if (!isMuted) {
            activeAudioCameraId?.takeIf { it in cameraIds } ?: cameraIds.firstOrNull()
        } else {
            null
        }

        val result = LinkedHashMap<String, AudioTilePolicy>(cameraIds.size)
        for (cameraId in cameraIds) {
            val isActiveUnmuted = !isMuted && cameraId == resolvedActiveId
            val isRecording = cameraId in recordingCameraIds
            when {
                isActiveUnmuted -> result[cameraId] = AudioTilePolicy(
                    audioTrackEnabled = true,
                    muted = false
                )
                isRecording -> result[cameraId] = AudioTilePolicy(
                    audioTrackEnabled = true,
                    muted = true
                )
                else -> result[cameraId] = AudioTilePolicy(
                    audioTrackEnabled = false,
                    muted = true
                )
            }
        }
        return result
    }

    fun applyToPlayers(
        players: Map<String, StreamPlayer>,
        activeAudioCameraId: String?,
        isMuted: Boolean,
        recordingCameraIds: Set<String>
    ): Map<String, AudioTilePolicy> {
        val assignments = computeAssignments(
            cameraIds = players.keys,
            activeAudioCameraId = activeAudioCameraId,
            isMuted = isMuted,
            recordingCameraIds = recordingCameraIds
        )
        for ((cameraId, policy) in assignments) {
            players[cameraId]?.setAudioMode(
                audioEnabled = policy.audioTrackEnabled,
                muted = policy.muted
            )
        }
        return assignments
    }

    fun applyToPlayer(player: Player, audioEnabled: Boolean, muted: Boolean) {
        val currentParams = player.trackSelectionParameters
        val shouldDisableAudio = !audioEnabled
        if (currentParams.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO) != shouldDisableAudio) {
            player.trackSelectionParameters = currentParams
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, shouldDisableAudio)
                .build()
        }
        val targetVolume = if (audioEnabled && !muted) 1.0f else 0.0f
        if (player.volume != targetVolume) {
            player.volume = targetVolume
        }
    }
}

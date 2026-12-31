/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.coordinator

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.CredentialVault
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.security.LogSanitizer
import com.babycam.core.onvif.OnvifMediaPtzClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PtzControlState(
    val cameraId: String,
    val isMoving: Boolean = false,
    val pan: Float = 0f,
    val tilt: Float = 0f,
    val lastError: String? = null
)

/**
 * Single-writer PTZ pan/tilt-only controller (E2) with:
 * - `0.15f` deadzone
 * - `|Δx| >= 0.15f || |Δy| >= 0.15f` vector change threshold + `1.5 s` keepalive heartbeat
 * - `2 s` dead-man watchdog + immediate preemptive `Stop` on focus loss / teardown
 * - `ptzTimeoutSupported = false` persistence when camera SOAP faults reject `<tptz:Timeout>`
 */
class PtzController(
    private val applicationScope: CoroutineScope,
    private val cameraRepository: CameraRepository,
    private val credentialVault: CredentialVault,
    private val onvifMediaPtzClient: OnvifMediaPtzClient,
    private val monotonicClock: MonotonicClock,
    private val deadzone: Float = DEFAULT_DEADZONE,
    private val changeThreshold: Float = DEFAULT_CHANGE_THRESHOLD,
    private val heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_INTERVAL_MS,
    private val deadManTimeoutMs: Long = DEFAULT_DEAD_MAN_TIMEOUT_MS,
    private val speedCapFactor: Float = DEFAULT_SPEED_CAP_FACTOR
) {
    private val _ptzStatus = MutableStateFlow<Map<String, PtzControlState>>(emptyMap())
    val ptzStatus: StateFlow<Map<String, PtzControlState>> = _ptzStatus.asStateFlow()

    private val actors = ConcurrentHashMap<String, CameraPtzActor>()

    fun onJoystickMove(cameraId: String, pan: Float, tilt: Float) {
        val clampedX = pan.coerceIn(-1f, 1f)
        val clampedY = tilt.coerceIn(-1f, 1f)
        if (hypot(clampedX.toDouble(), clampedY.toDouble()) < deadzone ||
            (abs(clampedX) < deadzone && abs(clampedY) < deadzone)
        ) {
            onStopRequest(cameraId)
            return
        }
        actorFor(cameraId).sendMove(clampedX, clampedY)
    }

    fun onStopRequest(cameraId: String) {
        actors[cameraId]?.sendStop()
    }

    fun onWindowFocusLost() {
        for (actor in actors.values) {
            actor.sendStop()
        }
    }

    private fun actorFor(cameraId: String): CameraPtzActor =
        actors.computeIfAbsent(cameraId) { id -> CameraPtzActor(id) }

    private sealed interface PtzCommand {
        data class Move(val pan: Float, val tilt: Float, val epoch: Long) : PtzCommand
        data class Heartbeat(val pan: Float, val tilt: Float, val epoch: Long) : PtzCommand
        data class Stop(val epoch: Long) : PtzCommand
    }

    private inner class CameraPtzActor(
        private val cameraId: String
    ) {
        private val epoch = AtomicLong(0L)
        private val mailbox = Channel<PtzCommand>(Channel.UNLIMITED)
        private var heartbeatJob: Job? = null
        private var deadManJob: Job? = null

        private var lastSentPan: Float = 0f
        private var lastSentTilt: Float = 0f
        private var lastSentAtMs: Long = 0L
        private var isMoving: Boolean = false

        init {
            applicationScope.launch {
                for (cmd in mailbox) {
                    handleCommand(cmd)
                }
            }
        }

        fun sendMove(pan: Float, tilt: Float) {
            val currentEpoch = epoch.get()
            mailbox.trySend(PtzCommand.Move(pan, tilt, currentEpoch))
        }

        fun sendStop() {
            val nextEpoch = epoch.incrementAndGet()
            heartbeatJob?.cancel()
            heartbeatJob = null
            deadManJob?.cancel()
            deadManJob = null
            mailbox.trySend(PtzCommand.Stop(nextEpoch))
        }

        private suspend fun handleCommand(cmd: PtzCommand) {
            when (cmd) {
                is PtzCommand.Move -> {
                    if (cmd.epoch != epoch.get()) return
                    // Renew dead-man watchdog ONLY on active user Move input (not internal Heartbeat)
                    scheduleDeadManWatchdog(cmd.epoch)
                    val nowMs = monotonicClock.elapsedRealtimeMs()
                    val deltaSignificant = !isMoving ||
                        abs(cmd.pan - lastSentPan) >= changeThreshold ||
                        abs(cmd.tilt - lastSentTilt) >= changeThreshold
                    val heartbeatDue = (nowMs - lastSentAtMs) >= heartbeatIntervalMs

                    if (deltaSignificant || heartbeatDue) {
                        executeMove(cmd.pan, cmd.tilt, cmd.epoch, nowMs)
                    }
                }

                is PtzCommand.Heartbeat -> {
                    if (cmd.epoch != epoch.get() || !isMoving) return
                    val nowMs = monotonicClock.elapsedRealtimeMs()
                    executeMove(cmd.pan, cmd.tilt, cmd.epoch, nowMs)
                }

                is PtzCommand.Stop -> {
                    // Drain stale move commands older than stop epoch automatically via epoch check
                    executeStop()
                }
            }
        }

        private suspend fun executeMove(pan: Float, tilt: Float, moveEpoch: Long, nowMs: Long) {
            if (moveEpoch != epoch.get()) return
            val resolved = resolveCameraAndPassword() ?: return
            val (camera, password) = resolved

            val mappedPan = mapAxis(pan, camera.ptzPanMin, camera.ptzPanMax)
            val mappedTilt = mapAxis(tilt, camera.ptzTiltMin, camera.ptzTiltMax)

            lastSentPan = pan
            lastSentTilt = tilt
            lastSentAtMs = nowMs
            isMoving = true

            _ptzStatus.update { current ->
                current + (cameraId to PtzControlState(
                    cameraId = cameraId,
                    isMoving = true,
                    pan = mappedPan,
                    tilt = mappedTilt,
                    lastError = null
                ))
            }

            if (heartbeatJob?.isActive != true) {
                scheduleHeartbeat(pan, tilt, moveEpoch)
            }

            val result = onvifMediaPtzClient.continuousMove(camera, password, mappedPan, mappedTilt)
            if (camera.ptzTimeoutSupported && !onvifMediaPtzClient.isPtzTimeoutSupported(cameraId)) {
                runCatching { cameraRepository.updatePtzTimeoutSupported(cameraId, false) }
            }

            if (result.isFailure && moveEpoch == epoch.get()) {
                val safeMsg = LogSanitizer.redact(
                    result.exceptionOrNull()?.message ?: "PTZ move failed"
                )
                _ptzStatus.update { current ->
                    current + (cameraId to PtzControlState(
                        cameraId = cameraId,
                        isMoving = false,
                        pan = 0f,
                        tilt = 0f,
                        lastError = safeMsg
                    ))
                }
            }
        }

        private suspend fun executeStop() {
            val wasMoving = isMoving
            isMoving = false
            lastSentPan = 0f
            lastSentTilt = 0f
            heartbeatJob?.cancel()
            heartbeatJob = null
            deadManJob?.cancel()
            deadManJob = null

            _ptzStatus.update { current ->
                current + (cameraId to PtzControlState(
                    cameraId = cameraId,
                    isMoving = false,
                    pan = 0f,
                    tilt = 0f,
                    lastError = current[cameraId]?.lastError
                ))
            }

            if (!wasMoving) return
            val resolved = resolveCameraAndPassword() ?: return
            val (camera, password) = resolved

            withContext(NonCancellable) {
                val stopResult = onvifMediaPtzClient.stopPtz(camera, password)
                if (stopResult.isFailure) {
                    val safeMsg = LogSanitizer.redact(
                        stopResult.exceptionOrNull()?.message ?: "PTZ stop failed"
                    )
                    _ptzStatus.update { current ->
                        current + (cameraId to PtzControlState(
                            cameraId = cameraId,
                            isMoving = false,
                            pan = 0f,
                            tilt = 0f,
                            lastError = safeMsg
                        ))
                    }
                }
            }
        }

        private fun scheduleHeartbeat(pan: Float, tilt: Float, moveEpoch: Long) {
            heartbeatJob?.cancel()
            heartbeatJob = applicationScope.launch {
                while (isActive && moveEpoch == epoch.get()) {
                    delay(heartbeatIntervalMs)
                    if (moveEpoch == epoch.get()) {
                        mailbox.trySend(PtzCommand.Heartbeat(pan, tilt, moveEpoch))
                    }
                }
            }
        }

        private fun scheduleDeadManWatchdog(moveEpoch: Long) {
            deadManJob?.cancel()
            deadManJob = applicationScope.launch {
                delay(deadManTimeoutMs)
                if (moveEpoch == epoch.get() && isMoving) {
                    sendStop()
                }
            }
        }

        private suspend fun resolveCameraAndPassword(): Pair<CameraConfig, String>? {
            val camera = cameraRepository.getById(cameraId) ?: return null
            if (!camera.ptzSupported || camera.ptzProfileToken.isNullOrBlank()) return null
            return when (val cred = credentialVault.readPassword(cameraId)) {
                is CredentialReadResult.Found -> camera to cred.plainPassword
                is CredentialReadResult.Corrupted -> {
                    runCatching { cameraRepository.markRequiresPasswordReentry(cameraId, true) }
                    _ptzStatus.update { current ->
                        current + (cameraId to PtzControlState(
                            cameraId = cameraId,
                            isMoving = false,
                            lastError = "Camera password requires re-entry"
                        ))
                    }
                    null
                }
                CredentialReadResult.Missing -> camera to ""
            }
        }

        private fun mapAxis(normalized: Float, minRange: Float, maxRange: Float): Float {
            val low = minOf(minRange, maxRange)
            val high = maxOf(minRange, maxRange)
            val scaled = (normalized * speedCapFactor).coerceIn(-1f, 1f)
            return if (scaled >= 0f) {
                (scaled * high).coerceIn(low, high)
            } else {
                (-scaled * low).coerceIn(low, high)
            }
        }
    }

    companion object {
        const val DEFAULT_DEADZONE = 0.15f
        const val DEFAULT_CHANGE_THRESHOLD = 0.15f
        const val DEFAULT_HEARTBEAT_INTERVAL_MS = 1_500L
        const val DEFAULT_DEAD_MAN_TIMEOUT_MS = 2_000L
        const val DEFAULT_SPEED_CAP_FACTOR = 0.75f
    }
}

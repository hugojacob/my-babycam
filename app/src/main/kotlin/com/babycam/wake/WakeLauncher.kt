/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.wake

import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.babycam.MonitorActivity
import com.babycam.R
import com.babycam.core.model.MonotonicClock
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Handles Android 15 BAL-compliant wake-up and timeout poking without ever setting
 * `FLAG_KEEP_SCREEN_ON`, touching brightness/volume, playing alert sounds, or acquiring
 * `ACQUIRE_CAUSES_WAKEUP` prior to posting `fullScreenIntent`.
 */
class WakeLauncher(
    private val context: Context,
    private val applicationScope: CoroutineScope,
    private val monotonicClock: MonotonicClock,
    private val isActivityStartedProvider: () -> Boolean,
    private val fullScreenWatchdogDelayMs: Long = FULLSCREEN_INTENT_WATCHDOG_MS,
    private val safetyCancelDelayMs: Long = WAKE_NOTIFICATION_SAFETY_TIMEOUT_MS,
    private val timeoutPokeHoldMs: Long = TIMEOUT_POKE_DURATION_MS,
    private val pokeThrottleMs: Long = DEFAULT_POKE_THROTTLE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val canUseFullScreenIntentProvider: (() -> Boolean)? = null
) {
    private val appContext = context.applicationContext
    private val powerManager: PowerManager? = appContext.getSystemService(PowerManager::class.java)
    private val notificationManager: NotificationManager? =
        appContext.getSystemService(NotificationManager::class.java)

    private val lock = Any()
    private val tokenLock = Any()

    private val pendingWakeTokens = object : LinkedHashMap<String, Boolean>(MAX_PENDING_TOKENS, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_PENDING_TOKENS
    }

    private val cpuWakeLock: PowerManager.WakeLock? by lazy {
        powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, CPU_WAKE_TAG)?.apply {
            setReferenceCounted(false)
        }
    }

    @Suppress("DEPRECATION")
    private val displayFallbackWakeLock: PowerManager.WakeLock? by lazy {
        powerManager?.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            DISPLAY_FALLBACK_WAKE_TAG
        )?.apply {
            setReferenceCounted(false)
        }
    }

    @Suppress("DEPRECATION")
    private val timeoutPokeWakeLock: PowerManager.WakeLock? by lazy {
        powerManager?.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
            TIMEOUT_POKE_WAKE_TAG
        )?.apply {
            setReferenceCounted(false)
        }
    }

    private var fallbackWatchdogJob: Job? = null
    private var safetyCancelJob: Job? = null
    private var pokeReleaseJob: Job? = null

    @Volatile
    private var lastPokeElapsedMs: Long = Long.MIN_VALUE

    fun ensureWakeChannel() {
        val nm = notificationManager ?: return
        val existing = nm.getNotificationChannel(WAKE_CHANNEL_ID)
        if (existing != null &&
            existing.importance == NotificationManager.IMPORTANCE_HIGH &&
            existing.sound == null &&
            !existing.shouldVibrate() &&
            !existing.shouldShowLights()
        ) {
            return
        }
        val channel = NotificationChannel(
            WAKE_CHANNEL_ID,
            appContext.getString(R.string.channel_wake_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.channel_wake_description)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    fun consumeWakeToken(intent: Intent?): Boolean {
        val token = intent?.getStringExtra(EXTRA_WAKE_TOKEN)
            ?.takeIf { it.isNotBlank() }
            ?: return false
        return synchronized(tokenLock) {
            pendingWakeTokens.remove(token) != null
        }
    }

    fun launchWake(cameraId: String, cameraName: String) {
        // Transient CPU partial lock ONLY; never acquire ACQUIRE_CAUSES_WAKEUP before fullScreenIntent!
        acquireCpuWakeLock()

        val wakeIntent = buildWakeIntent(cameraId)
        val isInteractive = powerManager?.isInteractive == true

        if (!isInteractive) {
            val nm = notificationManager
            val notificationsEnabled =
                runCatching { NotificationManagerCompat.from(appContext).areNotificationsEnabled() }
                    .getOrDefault(false)
            val canUseFsi = canUseFullScreenIntentProvider?.invoke()
                ?: (nm?.canUseFullScreenIntent() == true)
            val canUseFullScreen = notificationsEnabled && canUseFsi

            if (canUseFullScreen && nm != null) {
                ensureWakeChannel()
                val balBundle = buildCreatorBalBundle()
                val pendingIntent = PendingIntent.getActivity(
                    appContext,
                    WAKE_NOTIFICATION_ID,
                    wakeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    balBundle
                )
                val title = appContext.getString(R.string.wake_notification_title, cameraName)
                val text = appContext.getString(R.string.wake_notification_text)
                val notification = NotificationCompat.Builder(appContext, WAKE_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_babycam_notification)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .setSilent(true)
                    .setSound(null)
                    .setVibrate(null)
                    .setFullScreenIntent(pendingIntent, true)
                    .setContentIntent(pendingIntent)
                    .build()

                try {
                    nm.notify(WAKE_NOTIFICATION_ID, notification)
                    scheduleSafetyCancel()
                    scheduleFallbackWatchdog(wakeIntent)
                } catch (_: SecurityException) {
                    triggerDisplayFallbackLaunch(wakeIntent)
                }
            } else {
                triggerDisplayFallbackLaunch(wakeIntent)
            }
        } else {
            pokeScreenTimeout()
            if (!isActivityStartedProvider()) {
                runCatching { appContext.startActivity(wakeIntent, null) }
            }
        }
    }

    fun ensureDisplayWakeOnActivityCreate() {
        if (powerManager?.isInteractive == false) {
            acquireDisplayFallbackWakeLock()
        }
    }

    fun pokeScreenTimeout() {
        val lockInstance = timeoutPokeWakeLock ?: return
        synchronized(lock) {
            val nowMs = monotonicClock.elapsedRealtimeMs()
            if (lastPokeElapsedMs != Long.MIN_VALUE && (nowMs - lastPokeElapsedMs) < pokeThrottleMs) {
                return
            }
            lastPokeElapsedMs = nowMs
            pokeReleaseJob?.cancel()
            pokeReleaseJob = applicationScope.launch(ioDispatcher) {
                runCatching { lockInstance.acquire(timeoutPokeHoldMs + 200L) }
                delay(timeoutPokeHoldMs)
                withContext(NonCancellable) {
                    runCatching {
                        if (lockInstance.isHeld) {
                            lockInstance.release()
                        }
                    }
                }
            }
        }
    }

    fun onActivityFocusChanged(hasWindowFocus: Boolean, isDisplayOn: Boolean) {
        if (hasWindowFocus && isDisplayOn) {
            cancelWakeNotificationAndLocks()
        }
    }

    fun cancelWakeNotificationAndLocks() {
        synchronized(lock) {
            fallbackWatchdogJob?.cancel()
            fallbackWatchdogJob = null
            safetyCancelJob?.cancel()
            safetyCancelJob = null
        }
        notificationManager?.cancel(WAKE_NOTIFICATION_ID)
        applicationScope.launch(NonCancellable + ioDispatcher) {
            releaseWakeLockSafely(displayFallbackWakeLock)
            releaseWakeLockSafely(cpuWakeLock)
        }
    }

    private fun scheduleFallbackWatchdog(wakeIntent: Intent) {
        synchronized(lock) {
            fallbackWatchdogJob?.cancel()
            fallbackWatchdogJob = applicationScope.launch {
                delay(fullScreenWatchdogDelayMs)
                val interactiveNow = powerManager?.isInteractive == true
                if (!isActivityStartedProvider() || !interactiveNow) {
                    triggerDisplayFallbackLaunch(wakeIntent)
                }
            }
        }
    }

    private fun scheduleSafetyCancel() {
        synchronized(lock) {
            safetyCancelJob?.cancel()
            safetyCancelJob = applicationScope.launch {
                delay(safetyCancelDelayMs)
                notificationManager?.cancel(WAKE_NOTIFICATION_ID)
                applicationScope.launch(NonCancellable + ioDispatcher) {
                    releaseWakeLockSafely(displayFallbackWakeLock)
                    releaseWakeLockSafely(cpuWakeLock)
                }
            }
        }
    }

    private fun triggerDisplayFallbackLaunch(wakeIntent: Intent) {
        acquireDisplayFallbackWakeLock()
        runCatching { appContext.startActivity(wakeIntent, null) }
    }

    private fun acquireCpuWakeLock() {
        applicationScope.launch(ioDispatcher) {
            runCatching { cpuWakeLock?.acquire(CPU_WAKE_LOCK_TIMEOUT_MS) }
        }
    }

    private fun acquireDisplayFallbackWakeLock() {
        applicationScope.launch(ioDispatcher) {
            runCatching { displayFallbackWakeLock?.acquire(DISPLAY_FALLBACK_WAKE_LOCK_TIMEOUT_MS) }
        }
    }

    private fun releaseWakeLockSafely(wakeLock: PowerManager.WakeLock?) {
        if (wakeLock == null) return
        runCatching {
            if (wakeLock.isHeld) {
                wakeLock.release()
            }
        }
    }

    private fun issueWakeToken(): String {
        val token = UUID.randomUUID().toString()
        synchronized(tokenLock) {
            pendingWakeTokens[token] = true
        }
        return token
    }

    private fun buildWakeIntent(cameraId: String): Intent =
        Intent(appContext, MonitorActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            putExtra(EXTRA_FROM_ALERT_WAKE, true)
            putExtra(EXTRA_ALERT_CAMERA_ID, cameraId)
            putExtra(EXTRA_WAKE_TOKEN, issueWakeToken())
        }

    private fun buildCreatorBalBundle(): android.os.Bundle =
        ActivityOptions.makeBasic()
            .setPendingIntentCreatorBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            )
            .toBundle()

    companion object {
        const val WAKE_CHANNEL_ID = "babycam_wake_channel_v1"
        const val WAKE_NOTIFICATION_ID = 1002
        const val EXTRA_FROM_ALERT_WAKE = "com.babycam.extra.FROM_ALERT_WAKE"
        const val EXTRA_ALERT_CAMERA_ID = "com.babycam.extra.ALERT_CAMERA_ID"
        const val EXTRA_WAKE_TOKEN = "com.babycam.extra.WAKE_TOKEN"

        const val CPU_WAKE_LOCK_TIMEOUT_MS = 10_000L
        const val DISPLAY_FALLBACK_WAKE_LOCK_TIMEOUT_MS = 3_000L
        const val TIMEOUT_POKE_DURATION_MS = 100L
        const val DEFAULT_POKE_THROTTLE_MS = 1_000L
        const val FULLSCREEN_INTENT_WATCHDOG_MS = 450L
        const val WAKE_NOTIFICATION_SAFETY_TIMEOUT_MS = 10_000L

        private const val MAX_PENDING_TOKENS = 16
        private const val CPU_WAKE_TAG = "BabyCam:AlertCpuWake"
        private const val DISPLAY_FALLBACK_WAKE_TAG = "BabyCam:DisplayFallbackWake"
        private const val TIMEOUT_POKE_WAKE_TAG = "BabyCam:TimeoutPoke"
    }
}

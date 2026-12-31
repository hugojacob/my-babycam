/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.service

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.annotation.VisibleForTesting
import com.babycam.BabyCamApplication
import com.babycam.core.model.RawTapoNotification
import com.babycam.core.model.UserPreferences
import com.babycam.di.AppContainer
import java.util.concurrent.ThreadLocalRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Read-only [NotificationListenerService] that observes Tapo notifications without ever
 * modifying, cancelling, snoozing, or clearing Tapo's status-bar notifications (E4).
 */
open class TapoNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var rebindJob: Job? = null
    private var rebindAttempt: Int = 0

    @VisibleForTesting
    internal var containerOverride: AppContainer? = null

    @VisibleForTesting
    internal var rebindInvoker: (ComponentName) -> Unit = { component ->
        requestRebind(component)
    }

    @VisibleForTesting
    internal var rebindBaseDelayMs: Long = MIN_REBIND_BACKOFF_MS

    private val container: AppContainer
        get() = containerOverride ?: (applicationContext as BabyCamApplication).container

    override fun onListenerConnected() {
        super.onListenerConnected()
        rebindJob?.cancel()
        rebindJob = null
        rebindAttempt = 0
        val connectedAtWallMs = container.clockProvider.now().toEpochMilli()
        container.alertCoordinator.onNotificationListenerConnected(connectedAtWallMs)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        scheduleRebindWithBackoff()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val notification = sbn.notification ?: return
        val flags = notification.flags

        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) {
            return
        }

        val isGroupSummary = (flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val boundedRaw = extractBoundedNotification(sbn)

        serviceScope.launch {
            val prefs = container.userPreferencesRepository.current()
            processExtractedNotification(boundedRaw, isGroupSummary, prefs)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        container.alertCoordinator.onNotificationRemoved(sbn.key)
    }

    override fun onDestroy() {
        rebindJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    internal fun processExtractedNotification(
        raw: RawTapoNotification,
        isGroupSummary: Boolean,
        prefs: UserPreferences
    ) {
        if (raw.packageName != prefs.tapoPackageName) return

        if (isGroupSummary) {
            if (prefs.logIgnoredTapoSummaries) {
                container.alertCoordinator.onIgnoredTapoSummary(raw)
            }
            return
        }

        // Route directly to @Singleton AlertCoordinator (works even if BabyCamMonitorService is stopped)
        container.alertCoordinator.onTapoNotification(raw)
    }

    internal fun extractBoundedNotification(sbn: StatusBarNotification): RawTapoNotification {
        val extras = sbn.notification?.extras

        val title = firstNonBlankExtra(
            extras?.getCharSequence(Notification.EXTRA_TITLE),
            extras?.getCharSequence(Notification.EXTRA_TITLE_BIG),
            extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
        )?.take(MAX_EXTRA_CHARS)

        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()
            ?.take(MAX_EXTRA_CHARS)

        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?.toString()
            ?.take(MAX_EXTRA_CHARS)

        val subText = firstNonBlankExtra(
            extras?.getCharSequence(Notification.EXTRA_SUB_TEXT),
            extras?.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)
        )?.take(MAX_EXTRA_CHARS)

        val textLines = extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.asSequence()
            ?.map { it.toString().take(MAX_EXTRA_CHARS) }
            ?.take(MAX_TEXT_LINES)
            ?.toList()
            .orEmpty()

        return RawTapoNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            postTimeMs = sbn.postTime,
            title = title,
            text = text,
            bigText = bigText,
            subText = subText,
            textLines = textLines
        )
    }

    private fun scheduleRebindWithBackoff() {
        rebindJob?.cancel()
        rebindAttempt++
        val shift = (rebindAttempt - 1).coerceIn(0, 5)
        val rawDelay = (rebindBaseDelayMs shl shift).coerceAtMost(MAX_REBIND_BACKOFF_MS)
        val jitter = if (rebindBaseDelayMs >= 1_000L) {
            ThreadLocalRandom.current().nextDouble(0.85, 1.15)
        } else {
            1.0
        }
        val delayMs = (rawDelay * jitter).toLong().coerceIn(rebindBaseDelayMs, MAX_REBIND_BACKOFF_MS)

        rebindJob = serviceScope.launch {
            delay(delayMs)
            runCatching {
                rebindInvoker(ComponentName(this@TapoNotificationListenerService, TapoNotificationListenerService::class.java))
            }
        }
    }

    private fun firstNonBlankExtra(vararg values: CharSequence?): String? =
        values.firstOrNull { !it.isNullOrBlank() }?.toString()

    companion object {
        const val MAX_EXTRA_CHARS = 512
        const val MAX_TEXT_LINES = 10
        const val MIN_REBIND_BACKOFF_MS = 2_000L
        const val MAX_REBIND_BACKOFF_MS = 60_000L
    }
}

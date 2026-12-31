/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.annotation.VisibleForTesting
import com.babycam.BabyCamApplication
import com.babycam.core.model.RawTapoNotification
import com.babycam.di.AppContainer
import java.util.UUID

/**
 * Debug-only BroadcastReceiver registered dynamically in [BabyCamApplication] ONLY when
 * `(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0` with `DUMP` permission.
 * Supports E2E wake testing via `adb shell am broadcast -a com.babycam.debug.INJECT_TAPO_ALERT`.
 */
class DebugAlertTestReceiver(
    private val containerProvider: (Context) -> AppContainer = { ctx ->
        (ctx.applicationContext as BabyCamApplication).container
    }
) : BroadcastReceiver() {

    @VisibleForTesting
    internal var sentFromUidOverride: Int? = null

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != ACTION_INJECT_TAPO_ALERT) return

        val callerUid = sentFromUidOverride ?: sentFromUid
        val allowedCallerUids = intArrayOf(Process.SHELL_UID, Process.ROOT_UID, Process.myUid())
        if (callerUid != Process.INVALID_UID && callerUid !in allowedCallerUids) return

        val container = containerProvider(context)
        val nowMs = container.clockProvider.now().toEpochMilli()

        val raw = RawTapoNotification(
            key = intent.getStringExtra(EXTRA_KEY) ?: "debug:${UUID.randomUUID()}",
            packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: "com.tplink.iot",
            postTimeMs = intent.getLongExtra(EXTRA_POST_TIME_MS, nowMs),
            title = intent.getStringExtra(EXTRA_TITLE),
            text = intent.getStringExtra(EXTRA_TEXT),
            bigText = intent.getStringExtra(EXTRA_BIG_TEXT),
            subText = intent.getStringExtra(EXTRA_SUB_TEXT),
            textLines = intent.getStringArrayExtra(EXTRA_TEXT_LINES)?.toList().orEmpty()
        )
        container.alertCoordinator.onTapoNotification(raw)
    }

    companion object {
        const val ACTION_INJECT_TAPO_ALERT = "com.babycam.debug.INJECT_TAPO_ALERT"
        const val EXTRA_KEY = "key"
        const val EXTRA_PACKAGE_NAME = "package_name"
        const val EXTRA_POST_TIME_MS = "post_time_ms"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_BIG_TEXT = "big_text"
        const val EXTRA_SUB_TEXT = "sub_text"
        const val EXTRA_TEXT_LINES = "text_lines"
    }
}

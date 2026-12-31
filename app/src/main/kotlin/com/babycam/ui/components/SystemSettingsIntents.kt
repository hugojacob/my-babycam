/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.components

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Resolves an external OS Settings [Intent] strictly to a pre-installed system app component
 * (`PackageManager.MATCH_SYSTEM_ONLY`) and pins `intent.component` before launching.
 */
fun resolveSystemSettingsIntent(context: Context, intent: Intent): Intent? {
    val pm = context.packageManager
    val matches = runCatching {
        pm.queryIntentActivities(intent, PackageManager.MATCH_SYSTEM_ONLY)
    }.getOrDefault(emptyList())
    val match = matches.firstOrNull { it.activityInfo != null } ?: return null
    return Intent(intent).apply {
        component = ComponentName(match.activityInfo.packageName, match.activityInfo.name)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

fun launchSystemSettingsTarget(context: Context, candidates: List<Intent>): Boolean {
    for (candidate in candidates) {
        val resolved = resolveSystemSettingsIntent(context, candidate) ?: continue
        if (runCatching { context.startActivity(resolved) }.isSuccess) {
            return true
        }
    }
    val fallback = resolveSystemSettingsIntent(context, Intent(Settings.ACTION_SETTINGS))
        ?: return false
    return runCatching { context.startActivity(fallback) }.isSuccess
}

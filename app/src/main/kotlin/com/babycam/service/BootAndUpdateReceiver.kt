/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.service

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restores [BabyCamMonitorService] on device boot or sideloaded APK update with zero blocking I/O
 * in [onReceive] (E9 / Android 15 5-second FGS rule).
 */
class BootAndUpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val serviceIntent = Intent(context, BabyCamMonitorService::class.java)
        try {
            context.startForegroundService(serviceIntent)
        } catch (_: ForegroundServiceStartNotAllowedException) {
            // Safe no-op if OS blocks background FGS start; AlertCoordinator still handles NLS wakes.
        }
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED
        )
    }
}

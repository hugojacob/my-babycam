/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Process-scoped display state monitor hosted in `@Singleton` [applicationScope]
 * (NOT inside `BabyCamMonitorService`) so screen-off teardown & NonCancellable MP4 finalization
 * always run even when `monitoringEnabled == false` and the service is stopped (E8).
 */
class DisplayMonitor(
    context: Context,
    private val applicationScope: CoroutineScope,
    private val onScreenOffDetected: () -> Unit,
    private val onWakeWatchdogExpired: () -> Unit,
    private val wakeWatchdogTimeoutMs: Long = DEFAULT_WAKE_WATCHDOG_MS
) {
    private val appContext = context.applicationContext
    private val displayManager: DisplayManager? =
        appContext.getSystemService(DisplayManager::class.java)

    private val started = AtomicBoolean(false)
    private val watchdogLock = Any()
    private var wakeWatchdogJob: Job? = null

    @Volatile
    private var lastDefaultDisplayState: Int = Display.STATE_UNKNOWN

    private val _isDisplayOn = MutableStateFlow(readCurrentDisplayOn())
    val isDisplayOn: StateFlow<Boolean> = _isDisplayOn.asStateFlow()

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val newState = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: return
            handleDisplayStateTransition(newState)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                lastDefaultDisplayState = Display.STATE_OFF
                _isDisplayOn.value = false
                cancelWakeWatchdog()
                onScreenOffDetected()
            }
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return

        val initialState = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state
            ?: Display.STATE_UNKNOWN
        lastDefaultDisplayState = initialState
        _isDisplayOn.value = (initialState == Display.STATE_ON)

        displayManager?.registerDisplayListener(
            displayListener,
            Handler(Looper.getMainLooper())
        )
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        appContext.registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        cancelWakeWatchdog()
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        runCatching { appContext.unregisterReceiver(screenOffReceiver) }
    }

    fun refreshCurrentState() {
        val currentState = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: return
        lastDefaultDisplayState = currentState
        _isDisplayOn.value = (currentState == Display.STATE_ON)
        if (currentState == Display.STATE_ON) {
            cancelWakeWatchdog()
        }
    }

    fun startWakeWatchdog() {
        synchronized(watchdogLock) {
            wakeWatchdogJob?.cancel()
            wakeWatchdogJob = applicationScope.launch {
                delay(wakeWatchdogTimeoutMs)
                val stateNow = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state
                val displayIsOn = if (stateNow != null) {
                    stateNow == Display.STATE_ON
                } else {
                    _isDisplayOn.value
                }
                if (!displayIsOn) {
                    _isDisplayOn.value = false
                    onWakeWatchdogExpired()
                }
            }
        }
    }

    fun cancelWakeWatchdog() {
        synchronized(watchdogLock) {
            wakeWatchdogJob?.cancel()
            wakeWatchdogJob = null
        }
    }

    internal fun handleDisplayStateTransition(newState: Int) {
        val prev = lastDefaultDisplayState
        lastDefaultDisplayState = newState
        val nowOn = (newState == Display.STATE_ON)
        _isDisplayOn.value = nowOn
        if (nowOn) {
            cancelWakeWatchdog()
        }
        // Edge-triggered: only fire screen-off teardown on STATE_ON -> != STATE_ON
        if (prev == Display.STATE_ON && newState != Display.STATE_ON) {
            onScreenOffDetected()
        }
    }

    private fun readCurrentDisplayOn(): Boolean {
        val state = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state
        return state == Display.STATE_ON
    }

    companion object {
        const val DEFAULT_WAKE_WATCHDOG_MS = 3_000L
    }
}

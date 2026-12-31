/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.lifecycleScope
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.di.AppContainer
import com.babycam.service.BabyCamMonitorService
import com.babycam.wake.WakeLauncher
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SingleTask live monitor & settings host Activity.
 * - Declares `showWhenLocked="true"`, `turnScreenOn="true"`, and `configChanges` in manifest
 *   plus programmatic `setShowWhenLocked(true)` / `setTurnScreenOn(true)` in `onCreate`.
 * - Never sets `FLAG_KEEP_SCREEN_ON`, never adjusts brightness or system volume (E5, E6).
 * - Exits via `finishAndRemoveTask()` on sleep / backgrounding teardown.
 */
class MonitorActivity : ComponentActivity() {

    private var activitySessionId: Long = 0L

    @VisibleForTesting
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    private val container: AppContainer
        get() = (application as BabyCamApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        dismissSwipeKeyguardIfUnlocked()

        activitySessionId = nextSessionId.incrementAndGet()
        val coordinator = container.alertCoordinator
        coordinator.registerFinishActivityCallback(activitySessionId) {
            if (!isFinishing && !isDestroyed) {
                finishAndRemoveTask()
            }
        }
        coordinator.dispatch(WakeAlertAction.RegisterActivitySession(activitySessionId))

        handleLaunchDisambiguation(intent, savedInstanceState)

        setContent {
            container.rootEntrypoint.Content(container)
        }
    }

    override fun onStart() {
        super.onStart()
        container.alertCoordinator.onActivityVisibleChanged(true)
        container.displayMonitor.refreshCurrentState()

        lifecycleScope.launch {
            val prefs = withContext(ioDispatcher) {
                runCatching { container.userPreferencesRepository.current() }.getOrNull()
            }
            if (prefs?.monitoringEnabled == true) {
                runCatching {
                    startForegroundService(Intent(this@MonitorActivity, BabyCamMonitorService::class.java))
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        val currentLifecycle = container.alertCoordinator.state.value.lifecycleState
        val isAlertActive = currentLifecycle == MonitorLifecycleState.ALERT_FULLSCREEN ||
            currentLifecycle == MonitorLifecycleState.ALERT_SPLIT_MULTI
        val hasAlertFlag = intent.getBooleanExtra(WakeLauncher.EXTRA_FROM_ALERT_WAKE, false)
        val validWakeToken = hasAlertFlag && container.wakeLauncher.consumeWakeToken(intent)

        intent.removeExtra(WakeLauncher.EXTRA_FROM_ALERT_WAKE)
        intent.removeExtra(WakeLauncher.EXTRA_WAKE_TOKEN)

        if (validWakeToken && isAlertActive) {
            dismissSwipeKeyguardIfUnlocked()
            container.wakeLauncher.ensureDisplayWakeOnActivityCreate()
            container.alertCoordinator.onAlertWakeIntentReceived()
        } else if (container.alertCoordinator.state.value.lifecycleState == MonitorLifecycleState.IDLE_SCREEN_OFF) {
            triggerManualOpen()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        container.alertCoordinator.onActivityFocusChanged(hasFocus)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        container.alertCoordinator.onUserActivity()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            container.alertCoordinator.onActivityVisibleChanged(false)
            container.alertCoordinator.dispatch(
                WakeAlertAction.ActivityOnStop(
                    sessionId = activitySessionId,
                    isChangingConfigurations = false
                )
            )
        }
    }

    override fun onDestroy() {
        container.alertCoordinator.unregisterFinishActivityCallback(activitySessionId)
        super.onDestroy()
    }

    private fun handleLaunchDisambiguation(launchIntent: Intent?, savedInstanceState: Bundle?) {
        val currentLifecycle = container.alertCoordinator.state.value.lifecycleState
        val isAlertActive = currentLifecycle == MonitorLifecycleState.ALERT_FULLSCREEN ||
            currentLifecycle == MonitorLifecycleState.ALERT_SPLIT_MULTI
        val hasAlertFlag = launchIntent?.getBooleanExtra(WakeLauncher.EXTRA_FROM_ALERT_WAKE, false) == true
        val validWakeToken = hasAlertFlag && container.wakeLauncher.consumeWakeToken(launchIntent)

        launchIntent?.removeExtra(WakeLauncher.EXTRA_FROM_ALERT_WAKE)
        launchIntent?.removeExtra(WakeLauncher.EXTRA_WAKE_TOKEN)

        when {
            validWakeToken && isAlertActive -> {
                container.wakeLauncher.ensureDisplayWakeOnActivityCreate()
                container.alertCoordinator.onAlertWakeIntentReceived()
            }
            savedInstanceState != null ||
                isAlertActive ||
                currentLifecycle == MonitorLifecycleState.SETTINGS_GUARD -> {
                // Rebind to existing FSM state without emitting UserOpenManual
            }
            else -> {
                triggerManualOpen()
            }
        }
    }

    private fun triggerManualOpen() {
        lifecycleScope.launch {
            val (enabledIds, prefs, missingSetup) = withContext(ioDispatcher) {
                val cameras = runCatching { container.cameraRepository.getAll() }.getOrDefault(emptyList())
                val enabled = cameras.filter { it.enabled }.map { it.id }
                val userPrefs = runCatching { container.userPreferencesRepository.current() }.getOrNull()
                val missing = container.hasMissingCriticalSetup()
                Triple(enabled, userPrefs, missing)
            }
            if (enabledIds.isEmpty() || missingSetup) {
                container.alertCoordinator.dispatch(WakeAlertAction.UserEnterSettings)
            } else {
                container.alertCoordinator.dispatch(
                    WakeAlertAction.UserOpenManual(
                        enabledCameraIds = enabledIds,
                        defaultSplitAutoAudioCameraId = prefs?.defaultSplitAutoAudioCameraId,
                        preferImmersiveOnSplit = prefs?.fullscreenGridConfig?.preferImmersiveOnSplit == true
                    )
                )
            }
        }
    }

    private fun dismissSwipeKeyguardIfUnlocked() {
        val km = getSystemService(KeyguardManager::class.java) ?: return
        if (!km.isDeviceSecure && km.isKeyguardLocked) {
            runCatching { km.requestDismissKeyguard(this, null) }
        }
    }

    companion object {
        private val nextSessionId = AtomicLong(0L)
    }
}

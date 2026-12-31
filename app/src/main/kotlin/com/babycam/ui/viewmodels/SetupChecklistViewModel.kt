/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.babycam.coordinator.AlertCoordinator
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class SetupChecklistRowId {
    STAY_AWAKE_WHILE_CHARGING,
    NOTIFICATION_LISTENER,
    OVERLAY_PERMISSION,
    FULL_SCREEN_INTENT_AND_NOTIFICATIONS,
    BATTERY_OPTIMIZATION,
    DO_NOT_DISTURB
}

enum class SetupExternalTarget {
    DEVELOPER_OPTIONS,
    DISPLAY_SETTINGS,
    NOTIFICATION_LISTENER,
    APP_INFO_DETAILS,
    OVERLAY_PERMISSION,
    FULL_SCREEN_INTENT,
    APP_NOTIFICATIONS,
    BATTERY_OPTIMIZATION,
    DND_SETTINGS
}

data class SetupChecklistItem(
    val id: SetupChecklistRowId,
    val title: String,
    val subtitle: String,
    val isOk: Boolean,
    val isCritical: Boolean,
    val primaryTarget: SetupExternalTarget,
    val secondaryTarget: SetupExternalTarget? = null,
    val secondaryLabel: String? = null,
    val android15Tip: String? = null
)

data class SystemCheckSnapshot(
    val stayAwakeOff: Boolean = true,
    val screenOffTimeoutMillis: Long = 60_000L,
    val listenerOk: Boolean = true,
    val overlayOk: Boolean = true,
    val notificationsOk: Boolean = true,
    val fullScreenIntentOk: Boolean = true,
    val batteryOk: Boolean = true,
    val dndOk: Boolean = true
)

data class SetupChecklistUiState(
    val isLoaded: Boolean = false,
    val items: List<SetupChecklistItem> = emptyList(),
    val screenTimeoutLabel: String = "System default",
    val camerasRequiringPasswordReentry: List<CameraConfig> = emptyList(),
    val pixel3TipDismissed: Boolean = false,
    val hasCriticalMissing: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val canUseFullScreenIntent: Boolean = true,
    val notificationPermissionAttempted: Boolean = false,
    val showNotificationRationaleDialog: Boolean = false
)

interface SetupSystemInspector {
    fun isStayAwakeWhileChargingOff(): Boolean
    fun screenOffTimeoutMillis(): Long
    fun isNotificationListenerEnabled(): Boolean
    fun canDrawOverlays(): Boolean
    fun areNotificationsEnabled(): Boolean
    fun canUseFullScreenIntent(): Boolean
    fun isIgnoringBatteryOptimizations(): Boolean
    fun isDndAllowingWakeups(): Boolean

    fun hasMissingCriticalPermissions(): Boolean =
        !isStayAwakeWhileChargingOff() ||
            !isNotificationListenerEnabled() ||
            !canDrawOverlays() ||
            !areNotificationsEnabled() ||
            !canUseFullScreenIntent() ||
            !isIgnoringBatteryOptimizations()

    fun takeSnapshot(): SystemCheckSnapshot = SystemCheckSnapshot(
        stayAwakeOff = isStayAwakeWhileChargingOff(),
        screenOffTimeoutMillis = screenOffTimeoutMillis(),
        listenerOk = isNotificationListenerEnabled(),
        overlayOk = canDrawOverlays(),
        notificationsOk = areNotificationsEnabled(),
        fullScreenIntentOk = canUseFullScreenIntent(),
        batteryOk = isIgnoringBatteryOptimizations(),
        dndOk = isDndAllowingWakeups()
    )
}

class AndroidSetupSystemInspector(context: Context) : SetupSystemInspector {
    private val appContext = context.applicationContext
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)

    override fun isStayAwakeWhileChargingOff(): Boolean =
        runCatching {
            Settings.Global.getInt(
                appContext.contentResolver,
                Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
                0
            ) == 0
        }.getOrDefault(true)

    override fun screenOffTimeoutMillis(): Long =
        runCatching {
            Settings.System.getLong(
                appContext.contentResolver,
                Settings.System.SCREEN_OFF_TIMEOUT,
                60_000L
            )
        }.getOrDefault(60_000L)

    override fun isNotificationListenerEnabled(): Boolean =
        runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(appContext)
                .contains(appContext.packageName)
        }.getOrDefault(false)

    override fun canDrawOverlays(): Boolean =
        runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

    override fun areNotificationsEnabled(): Boolean =
        runCatching { NotificationManagerCompat.from(appContext).areNotificationsEnabled() }
            .getOrDefault(false)

    override fun canUseFullScreenIntent(): Boolean =
        runCatching { notificationManager?.canUseFullScreenIntent() == true }.getOrDefault(false)

    override fun isIgnoringBatteryOptimizations(): Boolean =
        runCatching { powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) == true }
            .getOrDefault(false)

    override fun isDndAllowingWakeups(): Boolean {
        val filter = runCatching { notificationManager?.currentInterruptionFilter }
            .getOrNull() ?: NotificationManager.INTERRUPTION_FILTER_ALL
        return filter == NotificationManager.INTERRUPTION_FILTER_ALL
    }

    companion object {
        fun buildIntent(context: Context, target: SetupExternalTarget): List<Intent> {
            val pkgUri = Uri.parse("package:${context.packageName}")
            return when (target) {
                SetupExternalTarget.DEVELOPER_OPTIONS -> listOf(
                    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                    Intent(Settings.ACTION_SETTINGS)
                )
                SetupExternalTarget.DISPLAY_SETTINGS -> listOf(
                    Intent(Settings.ACTION_DISPLAY_SETTINGS),
                    Intent(Settings.ACTION_SETTINGS)
                )
                SetupExternalTarget.NOTIFICATION_LISTENER -> listOf(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                    Intent(Settings.ACTION_SETTINGS)
                )
                SetupExternalTarget.APP_INFO_DETAILS -> listOf(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                )
                SetupExternalTarget.OVERLAY_PERMISSION -> listOf(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri),
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                )
                SetupExternalTarget.FULL_SCREEN_INTENT -> listOf(
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri),
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                )
                SetupExternalTarget.APP_NOTIFICATIONS -> listOf(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    },
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                )
                SetupExternalTarget.BATTERY_OPTIMIZATION -> listOf(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri),
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                )
                SetupExternalTarget.DND_SETTINGS -> listOf(
                    Intent("android.settings.ZEN_MODE_PRIORITY_SETTINGS"),
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                    Intent(Settings.ACTION_SOUND_SETTINGS)
                )
            }
        }
    }
}

class SetupChecklistViewModel(
    private val alertCoordinator: AlertCoordinator,
    private val cameraRepository: CameraRepository,
    private val systemInspector: SetupSystemInspector,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private val snapshotFlow = MutableStateFlow<SystemCheckSnapshot?>(null)
    private val pixel3TipDismissed = MutableStateFlow(false)
    private val notificationPermissionAttempted = MutableStateFlow(false)
    private val showNotificationRationaleDialog = MutableStateFlow(false)

    init {
        refreshChecks()
    }

    val uiState: StateFlow<SetupChecklistUiState> = combine(
        snapshotFlow,
        cameraRepository.cameras,
        pixel3TipDismissed,
        notificationPermissionAttempted,
        showNotificationRationaleDialog
    ) { snapshot, cameras, tipDismissed, permAttempted, showRationale ->
        if (snapshot == null) {
            SetupChecklistUiState(
                isLoaded = false,
                camerasRequiringPasswordReentry = cameras.filter { it.requiresPasswordReentry },
                pixel3TipDismissed = tipDismissed,
                notificationPermissionAttempted = permAttempted,
                showNotificationRationaleDialog = showRationale
            )
        } else {
            buildState(
                snapshot = snapshot,
                cameras = cameras,
                tipDismissed = tipDismissed,
                permAttempted = permAttempted,
                showRationale = showRationale
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SetupChecklistUiState()
    )

    fun refreshChecks() {
        viewModelScope.launch(ioDispatcher) {
            snapshotFlow.value = systemInspector.takeSnapshot()
        }
    }

    fun dismissPixel3Tip() {
        pixel3TipDismissed.value = true
    }

    fun setShowNotificationRationale(show: Boolean) {
        showNotificationRationaleDialog.value = show
    }

    fun markNotificationPermissionAttempted() {
        notificationPermissionAttempted.value = true
    }

    fun onExternalSettingsLaunch() {
        alertCoordinator.dispatch(WakeAlertAction.BeginExternalSettingsReturnTtl)
    }

    private fun buildState(
        snapshot: SystemCheckSnapshot,
        cameras: List<CameraConfig>,
        tipDismissed: Boolean,
        permAttempted: Boolean,
        showRationale: Boolean
    ): SetupChecklistUiState {
        val stayAwakeOff = snapshot.stayAwakeOff
        val listenerOk = snapshot.listenerOk
        val overlayOk = snapshot.overlayOk
        val notificationsOk = snapshot.notificationsOk
        val fsiOk = snapshot.fullScreenIntentOk
        val batteryOk = snapshot.batteryOk
        val dndOk = snapshot.dndOk

        val items = listOf(
            SetupChecklistItem(
                id = SetupChecklistRowId.STAY_AWAKE_WHILE_CHARGING,
                title = "Allow screen to sleep while charging",
                subtitle = if (stayAwakeOff) {
                    "Developer Option \"Stay awake\" is OFF — screen turns off normally"
                } else {
                    "Action needed: Developer Option \"Stay awake\" is ON (blocks auto-sleep)"
                },
                isOk = stayAwakeOff,
                isCritical = true,
                primaryTarget = SetupExternalTarget.DEVELOPER_OPTIONS,
                secondaryTarget = SetupExternalTarget.DISPLAY_SETTINGS,
                secondaryLabel = "Display"
            ),
            SetupChecklistItem(
                id = SetupChecklistRowId.NOTIFICATION_LISTENER,
                title = "Read Tapo cry notifications",
                subtitle = if (listenerOk) {
                    "Notification access enabled (read-only)"
                } else {
                    "Disabled — enable BabyCam in Notification Access"
                },
                isOk = listenerOk,
                isCritical = true,
                primaryTarget = SetupExternalTarget.NOTIFICATION_LISTENER,
                secondaryTarget = if (!listenerOk) SetupExternalTarget.APP_INFO_DETAILS else null,
                secondaryLabel = if (!listenerOk) "App Info" else null,
                android15Tip = if (!listenerOk) {
                    "Sideloaded on Android 15: If toggle is greyed out, tap App Info → ⋮ (top right) → Allow restricted settings first."
                } else {
                    null
                }
            ),
            SetupChecklistItem(
                id = SetupChecklistRowId.OVERLAY_PERMISSION,
                title = "Bring live video to the front",
                subtitle = if (overlayOk) {
                    "Allowed over other apps"
                } else {
                    "Disabled — allow \"Display over other apps\" for background wake"
                },
                isOk = overlayOk,
                isCritical = true,
                primaryTarget = SetupExternalTarget.OVERLAY_PERMISSION
            ),
            SetupChecklistItem(
                id = SetupChecklistRowId.FULL_SCREEN_INTENT_AND_NOTIFICATIONS,
                title = "Wake screen for alerts",
                subtitle = when {
                    notificationsOk && fsiOk -> "Notifications & full-screen wake allowed"
                    !notificationsOk -> "Notifications permission disabled — tap Fix to allow"
                    else -> "Full-screen intent disabled — tap Fix to allow screen-off wake"
                },
                isOk = notificationsOk && fsiOk,
                isCritical = true,
                primaryTarget = if (!notificationsOk) {
                    SetupExternalTarget.APP_NOTIFICATIONS
                } else {
                    SetupExternalTarget.FULL_SCREEN_INTENT
                },
                secondaryTarget = if (notificationsOk && !fsiOk) {
                    SetupExternalTarget.APP_NOTIFICATIONS
                } else if (!notificationsOk && !fsiOk) {
                    SetupExternalTarget.FULL_SCREEN_INTENT
                } else {
                    null
                },
                secondaryLabel = if (!notificationsOk && !fsiOk) "Full-Screen" else null
            ),
            SetupChecklistItem(
                id = SetupChecklistRowId.BATTERY_OPTIMIZATION,
                title = "Unrestricted background running",
                subtitle = if (batteryOk) {
                    "Battery optimization bypassed"
                } else {
                    "Restricted — exempt BabyCam so motion & cry alerts stay instant"
                },
                isOk = batteryOk,
                isCritical = true,
                primaryTarget = SetupExternalTarget.BATTERY_OPTIMIZATION
            ),
            SetupChecklistItem(
                id = SetupChecklistRowId.DO_NOT_DISTURB,
                title = "Do Not Disturb allows wake-ups",
                subtitle = if (dndOk) {
                    "Do Not Disturb is off"
                } else {
                    "DND is active — may block full-screen wake unless BabyCam is allowed"
                },
                isOk = dndOk,
                isCritical = false,
                primaryTarget = SetupExternalTarget.DND_SETTINGS
            )
        )

        val reentryCameras = cameras.filter { it.requiresPasswordReentry }
        val timeoutLabel = formatTimeoutMillis(snapshot.screenOffTimeoutMillis)

        return SetupChecklistUiState(
            isLoaded = true,
            items = items,
            screenTimeoutLabel = timeoutLabel,
            camerasRequiringPasswordReentry = reentryCameras,
            pixel3TipDismissed = tipDismissed,
            hasCriticalMissing = items.any { it.isCritical && !it.isOk },
            notificationsEnabled = notificationsOk,
            canUseFullScreenIntent = fsiOk,
            notificationPermissionAttempted = permAttempted,
            showNotificationRationaleDialog = showRationale
        )
    }

    companion object {
        fun formatTimeoutMillis(timeoutMs: Long): String {
            if (timeoutMs <= 0L) return "Unknown"
            if (timeoutMs >= 3_600_000L * 24) return "Never"
            val totalSeconds = timeoutMs / 1_000L
            return when {
                totalSeconds < 60L -> "$totalSeconds seconds"
                totalSeconds == 60L -> "1 minute"
                totalSeconds < 3600L -> "${totalSeconds / 60L} minutes"
                else -> "${totalSeconds / 3600L} hours"
            }
        }
    }

    class Factory(
        private val alertCoordinator: AlertCoordinator,
        private val cameraRepository: CameraRepository,
        private val systemInspector: SetupSystemInspector,
        private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SetupChecklistViewModel(
                alertCoordinator = alertCoordinator,
                cameraRepository = cameraRepository,
                systemInspector = systemInspector,
                ioDispatcher = ioDispatcher
            ) as T
    }
}

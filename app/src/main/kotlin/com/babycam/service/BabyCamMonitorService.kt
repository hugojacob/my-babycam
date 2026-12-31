/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import com.babycam.BabyCamApplication
import com.babycam.MonitorActivity
import com.babycam.R
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import com.babycam.core.onvif.PullPointHealth
import com.babycam.di.AppContainer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Long-lived `specialUse` Foreground Service (E9) that maintains Wi-Fi lock, `TRANSPORT_WIFI`
 * `NetworkCallback`, per-camera ONVIF `PullPoint` supervisors, and auto-managed CPU `PARTIAL_WAKE_LOCK`.
 * Never plays audio or hosts screen-off teardown (`DisplayMonitor` lives in `ApplicationScope`).
 */
class BabyCamMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wifiReconnectSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    private val pullPointJobs = ConcurrentHashMap<String, PullPointEntry>()

    private var wifiLock: WifiManager.WifiLock? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var connectivityManager: ConnectivityManager? = null

    @VisibleForTesting
    internal var containerOverride: AppContainer? = null

    private val container: AppContainer
        get() = containerOverride ?: (applicationContext as BabyCamApplication).container

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureMonitorNotificationChannel()
        if (!startForegroundSafely()) {
            return
        }

        acquireWifiLock()
        registerWifiNetworkCallback()
        requestTapoListenerRebind()
        observeMonitoringConfig()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureMonitorNotificationChannel()
        if (!startForegroundSafely()) {
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startForegroundSafely(): Boolean {
        return try {
            startForeground(
                NOTIFICATION_ID_MONITOR,
                buildMonitorNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
            true
        } catch (_: ForegroundServiceStartNotAllowedException) {
            stopSelf()
            false
        } catch (_: SecurityException) {
            stopSelf()
            false
        }
    }

    override fun onDestroy() {
        cancelAllPullPointJobs()
        releaseCpuWakeLock()
        unregisterWifiNetworkCallback()
        releaseWifiLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureMonitorNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(MONITOR_CHANNEL_ID)
        if (existing != null &&
            existing.importance == NotificationManager.IMPORTANCE_LOW &&
            existing.sound == null &&
            !existing.shouldVibrate() &&
            !existing.shouldShowLights()
        ) {
            return
        }
        val channel = NotificationChannel(
            MONITOR_CHANNEL_ID,
            getString(R.string.channel_monitor_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_monitor_description)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildMonitorNotification(): Notification {
        val launchIntent = Intent(this, MonitorActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID_MONITOR,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, MONITOR_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_babycam_notification)
            .setContentTitle(getString(R.string.monitor_notification_title))
            .setContentText(getString(R.string.monitor_notification_text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun observeMonitoringConfig() {
        serviceScope.launch {
            combine(
                container.userPreferencesRepository.preferences,
                container.cameraRepository.cameras,
                container.scheduleRepository.schedules
            ) { prefs, cameras, schedules ->
                Triple(prefs, cameras, schedules)
            }.collect { (prefs, cameras, schedules) ->
                if (!prefs.monitoringEnabled) {
                    cancelAllPullPointJobs()
                    releaseCpuWakeLock()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collect
                }

                reconcilePullPointJobs(prefs, cameras, schedules)
                reconcileCpuWakeLock(prefs)
            }
        }
    }

    private suspend fun reconcilePullPointJobs(
        prefs: UserPreferences,
        cameras: List<CameraConfig>,
        schedules: List<CameraSchedule>
    ) {
        val schedulesByCamera = schedules.groupBy { it.cameraId }
        val eligibleById = LinkedHashMap<String, PullPointFingerprint>()

        for (camera in cameras) {
            val camSchedules = schedulesByCamera[camera.id].orEmpty()
            val hasEnabledMotionSchedule = camSchedules.any { schedule ->
                schedule.enabled &&
                    schedule.isStructurallyValid() &&
                    TriggerType.ONVIF_MOTION in schedule.triggers
            }
            val eligible = camera.enabled &&
                !camera.requiresPasswordReentry &&
                hasEnabledMotionSchedule

            if (eligible) {
                eligibleById[camera.id] = PullPointFingerprint(
                    camera = camera,
                    debounceSeconds = prefs.triggerDebounceSeconds
                )
            }
        }

        // Cancel jobs that are no longer eligible
        val toRemove = pullPointJobs.keys.filter { it !in eligibleById }
        for (cameraId in toRemove) {
            pullPointJobs.remove(cameraId)?.job?.cancel()
            container.alertCoordinator.updatePullPointHealth(cameraId, PullPointHealth.Paused)
        }

        // Start or restart jobs whose camera endpoint/credentials/debounce changed
        for ((cameraId, fingerprint) in eligibleById) {
            val existing = pullPointJobs[cameraId]
            if (existing != null &&
                existing.job.isActive &&
                existing.fingerprint == fingerprint
            ) {
                continue
            }

            existing?.job?.cancel()

            val password = when (val cred = container.credentialVault.readPassword(cameraId)) {
                is CredentialReadResult.Found -> cred.plainPassword
                is CredentialReadResult.Corrupted -> {
                    runCatching { container.cameraRepository.markRequiresPasswordReentry(cameraId, true) }
                    container.alertCoordinator.updatePullPointHealth(
                        cameraId,
                        PullPointHealth.AuthOrClockError("Camera password requires re-entry")
                    )
                    pullPointJobs.remove(cameraId)
                    continue
                }
                CredentialReadResult.Missing -> ""
            }

            val job = serviceScope.launch {
                container.onvifEventSubscriber.runLoop(
                    camera = fingerprint.camera,
                    password = password,
                    debounceSeconds = fingerprint.debounceSeconds,
                    onMotionDetected = { event ->
                        container.alertCoordinator.onOnvifMotion(event)
                    },
                    onHealthChanged = { health ->
                        container.alertCoordinator.updatePullPointHealth(cameraId, health)
                    },
                    wifiReconnectSignal = wifiReconnectSignal
                )
            }
            pullPointJobs[cameraId] = PullPointEntry(fingerprint = fingerprint, job = job)
        }
    }

    private fun reconcileCpuWakeLock(prefs: UserPreferences) {
        val shouldHold = pullPointJobs.values.any { it.job.isActive } ||
            prefs.holdCpuWakeLockWhileMonitoring
        if (shouldHold) {
            acquireCpuWakeLock()
        } else {
            releaseCpuWakeLock()
        }
    }

    private fun cancelAllPullPointJobs() {
        val entries = pullPointJobs.values.toList()
        pullPointJobs.clear()
        for (entry in entries) {
            entry.job.cancel()
        }
    }

    private fun acquireWifiLock() {
        if (wifiLock != null) return
        val wm = getSystemService(WifiManager::class.java) ?: return
        @Suppress("DEPRECATION")
        val lock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WIFI_LOCK_TAG).apply {
            setReferenceCounted(false)
        }
        runCatching { lock.acquire() }
        wifiLock = lock
    }

    private fun releaseWifiLock() {
        val lock = wifiLock ?: return
        wifiLock = null
        runCatching {
            if (lock.isHeld) {
                lock.release()
            }
        }
    }

    private fun acquireCpuWakeLock() {
        val existing = cpuWakeLock
        if (existing != null) {
            if (!existing.isHeld) {
                runCatching { existing.acquire() }
            }
            return
        }
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, CPU_WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
        }
        runCatching { lock.acquire() }
        cpuWakeLock = lock
    }

    private fun releaseCpuWakeLock() {
        val lock = cpuWakeLock ?: return
        runCatching {
            if (lock.isHeld) {
                lock.release()
            }
        }
    }

    private fun registerWifiNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = cm
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiReconnectSignal.tryEmit(Unit)
            }
        }
        networkCallback = callback
        runCatching { cm.registerNetworkCallback(request, callback) }
    }

    private fun unregisterWifiNetworkCallback() {
        val cm = connectivityManager ?: return
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun requestTapoListenerRebind() {
        runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(this, TapoNotificationListenerService::class.java)
            )
        }
    }

    @VisibleForTesting
    internal fun isHoldingCpuWakeLock(): Boolean = cpuWakeLock?.isHeld == true

    @VisibleForTesting
    internal fun isHoldingWifiLock(): Boolean = wifiLock?.isHeld == true

    @VisibleForTesting
    internal fun activePullPointCameraIds(): Set<String> =
        pullPointJobs.filterValues { it.job.isActive }.keys.toSet()

    private data class PullPointFingerprint(
        val camera: CameraConfig,
        val debounceSeconds: Int
    )

    private data class PullPointEntry(
        val fingerprint: PullPointFingerprint,
        val job: Job
    )

    companion object {
        const val MONITOR_CHANNEL_ID = "babycam_monitor_channel_v1"
        const val NOTIFICATION_ID_MONITOR = 1001
        private const val WIFI_LOCK_TAG = "BabyCam:MonitorWifiLock"
        private const val CPU_WAKE_LOCK_TAG = "BabyCam:PullPointCpuWakeLock"
    }
}

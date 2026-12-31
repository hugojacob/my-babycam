/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui

import android.content.Context
import com.babycam.coordinator.AlertCoordinator
import com.babycam.coordinator.PtzController
import com.babycam.core.alerts.ScheduleEvaluator
import com.babycam.core.alerts.TapoNotificationMatcher
import com.babycam.core.alerts.WakeAlertStateMachine
import com.babycam.core.data.backup.ConfigBackupManager
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertLogRepository
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.CredentialVault
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.ScheduleRepository
import com.babycam.core.model.TriggerType
import com.babycam.core.model.UserPreferences
import com.babycam.core.model.UserPreferencesRepository
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.onvif.MulticastGuard
import com.babycam.core.onvif.OnvifDiscoveryClient
import com.babycam.core.onvif.OnvifEventSubscriber
import com.babycam.core.onvif.OnvifMediaPtzClient
import com.babycam.core.onvif.PullParserProvider
import com.babycam.core.onvif.WifiNetworkBinding
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.core.streaming.RecordingSink
import com.babycam.core.streaming.StreamPlayer
import com.babycam.core.streaming.StreamPlayerFactory
import com.babycam.core.streaming.impl.AudioFocusController
import com.babycam.core.streaming.impl.MediaCaptureManager
import com.babycam.core.streaming.impl.MediaStoreBridge
import com.babycam.core.streaming.impl.RtspStreamManager
import com.babycam.core.streaming.impl.StorageSpaceChecker
import com.babycam.di.AndroidXmlPullParserProvider
import com.babycam.di.AppContainer
import com.babycam.ui.navigation.BabyCamRootEntrypoint
import com.babycam.ui.navigation.PlaceholderBabyCamRootEntrypoint
import com.babycam.ui.viewmodels.SetupSystemInspector
import com.babycam.wake.DisplayMonitor
import com.babycam.wake.WakeLauncher
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient

internal class UiTestClockProvider(
    var currentNow: Instant = Instant.parse("2026-12-30T22:00:00Z")
) : ClockProvider {
    override fun now(): Instant = currentNow
    override fun zoneId(): ZoneId = ZoneId.of("UTC")
}

internal class UiTestMonotonicClock(var elapsedMs: Long = 10_000L) : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = elapsedMs
}

internal class UiTestCameraRepository(
    initial: List<CameraConfig> = emptyList()
) : CameraRepository {
    private val _cameras = MutableStateFlow(initial)
    override val cameras: Flow<List<CameraConfig>> = _cameras.asStateFlow()
    override suspend fun getAll(): List<CameraConfig> = _cameras.value
    override suspend fun getById(id: String): CameraConfig? = _cameras.value.firstOrNull { it.id == id }
    override suspend fun upsert(camera: CameraConfig, plainPassword: String?) {
        _cameras.update { list -> (list.filterNot { it.id == camera.id } + camera).sortedBy { it.sortOrder } }
    }
    override suspend fun setEnabled(cameraId: String, enabled: Boolean) {
        _cameras.update { list -> list.map { if (it.id == cameraId) it.copy(enabled = enabled) else it } }
    }
    override suspend fun updateClockOffset(cameraId: String, offsetMs: Long) = Unit
    override suspend fun updatePtzTimeoutSupported(cameraId: String, supported: Boolean) = Unit
    override suspend fun markRequiresPasswordReentry(cameraId: String, required: Boolean) {
        _cameras.update { list -> list.map { if (it.id == cameraId) it.copy(requiresPasswordReentry = required) else it } }
    }
    override suspend fun delete(cameraId: String) {
        _cameras.update { list -> list.filterNot { it.id == cameraId } }
    }
}

internal class UiTestScheduleRepository(
    initial: List<CameraSchedule> = emptyList()
) : ScheduleRepository {
    private val _schedules = MutableStateFlow(initial)
    override val schedules: Flow<List<CameraSchedule>> = _schedules.asStateFlow()
    override fun schedulesForCamera(cameraId: String): Flow<List<CameraSchedule>> =
        _schedules.map { list -> list.filter { it.cameraId == cameraId } }
    override suspend fun getAll(): List<CameraSchedule> = _schedules.value
    override suspend fun upsert(schedule: CameraSchedule) {
        _schedules.update { list -> list.filterNot { it.id == schedule.id } + schedule }
    }
    override suspend fun setEnabled(scheduleId: String, enabled: Boolean) {
        _schedules.update { list -> list.map { if (it.id == scheduleId) it.copy(enabled = enabled) else it } }
    }
    override suspend fun delete(scheduleId: String) {
        _schedules.update { list -> list.filterNot { it.id == scheduleId } }
    }
}

internal class UiTestAlertLogRepository(
    initial: List<AlertLogEntry> = emptyList()
) : AlertLogRepository {
    private val _logs = MutableStateFlow(initial)
    private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
    override fun observeLogs(limit: Int): Flow<List<AlertLogEntry>> = _logs.map { it.take(limit) }
    override suspend fun append(entry: AlertLogEntry, maxEntries: Int, retentionDays: Int) {
        _logs.update { (listOf(entry.copy(id = nextId++)) + it).take(maxEntries) }
    }
    override suspend fun clearAll() {
        _logs.value = emptyList()
    }
}

internal class UiTestUserPreferencesRepository(
    initial: UserPreferences = UserPreferences()
) : UserPreferencesRepository {
    private val _prefs = MutableStateFlow(initial)
    override val preferences: Flow<UserPreferences> = _prefs.asStateFlow()
    override suspend fun current(): UserPreferences = _prefs.value
    override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
        _prefs.update(transform)
    }
}

internal class UiTestCredentialVault : CredentialVault {
    private val map = mutableMapOf<String, String>()
    override suspend fun savePassword(cameraId: String, plainPassword: String) {
        map[cameraId] = plainPassword
    }
    override suspend fun readPassword(cameraId: String): CredentialReadResult =
        map[cameraId]?.let { CredentialReadResult.Found(it) } ?: CredentialReadResult.Missing
    override suspend fun deletePassword(cameraId: String) {
        map.remove(cameraId)
    }
}

internal class UiTestSetupInspector(
    var stayAwakeOff: Boolean = true,
    var listenerOk: Boolean = true,
    var overlayOk: Boolean = true,
    var notificationsOk: Boolean = true,
    var fullScreenIntentOk: Boolean = true,
    var batteryOk: Boolean = true,
    var dndOk: Boolean = true
) : SetupSystemInspector {
    override fun isStayAwakeWhileChargingOff() = stayAwakeOff
    override fun screenOffTimeoutMillis() = 120_000L
    override fun isNotificationListenerEnabled() = listenerOk
    override fun canDrawOverlays() = overlayOk
    override fun areNotificationsEnabled() = notificationsOk
    override fun canUseFullScreenIntent() = fullScreenIntentOk
    override fun isIgnoringBatteryOptimizations() = batteryOk
    override fun isDndAllowingWakeups() = dndOk
}

internal class UiTestAppContainer(
    context: Context,
    initialCameras: List<CameraConfig> = emptyList(),
    initialSchedules: List<CameraSchedule> = emptyList(),
    initialLogs: List<AlertLogEntry> = emptyList()
) : AppContainer {
    private val appContext = context.applicationContext
    override val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val testClock = UiTestClockProvider()
    val testMonotonic = UiTestMonotonicClock()
    override val clockProvider: ClockProvider = testClock
    override val monotonicClock: MonotonicClock = testMonotonic
    override val lanPolicy: LanPolicy = LanPolicy()
    override val pullParserProvider: PullParserProvider = AndroidXmlPullParserProvider()
    override val multicastGuard: MulticastGuard = object : MulticastGuard {
        override suspend fun <T> withMulticastLock(
            tag: String,
            block: suspend (WifiNetworkBinding?) -> T
        ): T = block(null)
    }
    override val database: BabyCamDatabase by lazy { BabyCamDatabase.createInMemory(appContext) }
    override val credentialVault: CredentialVault = UiTestCredentialVault()
    val fakeCameras = UiTestCameraRepository(initialCameras)
    override val cameraRepository: CameraRepository = fakeCameras
    val fakeSchedules = UiTestScheduleRepository(initialSchedules)
    override val scheduleRepository: ScheduleRepository = fakeSchedules
    val fakeLogs = UiTestAlertLogRepository(initialLogs)
    override val alertLogRepository: AlertLogRepository = fakeLogs
    val fakePrefs = UiTestUserPreferencesRepository()
    override val userPreferencesRepository: UserPreferencesRepository = fakePrefs
    override val configBackupManager: ConfigBackupManager by lazy {
        ConfigBackupManager(
            database,
            cameraRepository,
            scheduleRepository,
            userPreferencesRepository,
            credentialVault,
            clockProvider,
            lanPolicy
        )
    }
    private val okHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
    override val onvifDiscoveryClient: OnvifDiscoveryClient = OnvifDiscoveryClient(multicastGuard, pullParserProvider, lanPolicy)
    override val onvifMediaPtzClient: OnvifMediaPtzClient = OnvifMediaPtzClient(okHttp, pullParserProvider, clockProvider, lanPolicy)
    override val onvifEventSubscriber: OnvifEventSubscriber = OnvifEventSubscriber(
        onvifMediaPtzClient,
        okHttp,
        pullParserProvider,
        clockProvider,
        monotonicClock,
        lanPolicy
    )
    override val scheduleEvaluator: ScheduleEvaluator = ScheduleEvaluator()
    override val tapoNotificationMatcher: TapoNotificationMatcher = TapoNotificationMatcher()
    override val wakeAlertStateMachine: WakeAlertStateMachine = WakeAlertStateMachine(monotonicClock)
    override val audioFocusController: AudioFocusController = AudioFocusController()
    override val rtspStreamManager: RtspStreamManager = RtspStreamManager(
        playerFactory = object : StreamPlayerFactory {
            override fun create(cameraId: String): StreamPlayer {
                return object : StreamPlayer {
                    private val _diag = MutableStateFlow(
                        PlayerDiagnostics(cameraId, ResolvedStreamTier.SD_SUB, PlayerPlaybackState.PLAYING, isMuted = false)
                    )
                    override val diagnostics: StateFlow<PlayerDiagnostics> = _diag.asStateFlow()
                    override fun attachSurface(surfaceHandle: Any) = Unit
                    override fun detachSurface() = Unit
                    override fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean) = Unit
                    override fun setAudioMode(audioEnabled: Boolean, muted: Boolean) = Unit
                    override fun startRecording(sink: RecordingSink): Result<Unit> = Result.success(Unit)
                    override suspend fun stopRecording(): Result<String?> = Result.success(null)
                    override fun stopAndRelease() = Unit
                }
            }
        },
        audioFocusController = audioFocusController,
        startupStaggerMs = 0L
    )
    override val mediaCaptureManager: MediaCaptureManager = MediaCaptureManager(
        context = appContext,
        streamManager = rtspStreamManager,
        storageSpaceChecker = StorageSpaceChecker { 500L * 1024L * 1024L },
        mediaStoreBridge = object : MediaStoreBridge {
            override fun insertPendingImage(displayName: String, relativePath: String) = null
            override fun openOutputStream(uri: android.net.Uri): OutputStream = ByteArrayOutputStream()
            override fun markNotPending(uri: android.net.Uri) = Unit
            override fun delete(uri: android.net.Uri) = Unit
            override fun sweepOrphanedPending(olderThanEpochSeconds: Long) = 0
            override fun createRecordingSink(displayName: String, relativePath: String) =
                object : RecordingSink {
                    override val displayName = displayName
                    override fun openFileDescriptor(): Any = Unit
                    override suspend fun markComplete() = Unit
                    override suspend fun abortAndDelete() = Unit
                    override fun close() = Unit
                }
        }
    )
    override val wakeLauncher: WakeLauncher = WakeLauncher(
        context = appContext,
        applicationScope = applicationScope,
        monotonicClock = monotonicClock,
        isActivityStartedProvider = { false }
    )
    override val displayMonitor: DisplayMonitor = DisplayMonitor(appContext, applicationScope, {}, {})
    override val ptzController: PtzController = PtzController(
        applicationScope,
        cameraRepository,
        credentialVault,
        onvifMediaPtzClient,
        monotonicClock
    )
    override val alertCoordinator: AlertCoordinator = AlertCoordinator(
        applicationScope,
        cameraRepository,
        scheduleRepository,
        alertLogRepository,
        userPreferencesRepository,
        credentialVault,
        scheduleEvaluator,
        tapoNotificationMatcher,
        wakeAlertStateMachine,
        rtspStreamManager,
        mediaCaptureManager,
        ptzController,
        wakeLauncher,
        displayMonitor,
        clockProvider,
        monotonicClock
    )
    override val rootEntrypoint: BabyCamRootEntrypoint = PlaceholderBabyCamRootEntrypoint

    companion object {
        fun sampleCam(
            id: String,
            name: String,
            ptz: Boolean = false,
            host: String = "192.168.1.50",
            enabled: Boolean = true
        ) = CameraConfig(
            id = id,
            displayName = name,
            enabled = enabled,
            host = host,
            onvifPort = 2020,
            username = "admin",
            hasStoredPassword = true,
            mainStreamUri = "rtsp://$host:554/stream1",
            subStreamUri = "rtsp://$host:554/stream2",
            ptzSupported = ptz,
            ptzProfileToken = if (ptz) "profile_1" else null,
            onvifMotionSupported = true
        )

        fun sampleSchedule(
            id: String,
            cameraId: String,
            name: String = "Night"
        ) = CameraSchedule(
            id = id,
            cameraId = cameraId,
            name = name,
            enabled = true,
            activeDays = DayOfWeek.entries.toSet(),
            startTime = LocalTime.of(20, 30),
            endTime = LocalTime.of(7, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
    }
}

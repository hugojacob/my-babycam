/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam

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
import com.babycam.wake.DisplayMonitor
import com.babycam.wake.WakeLauncher
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient

class MutableClockProvider(
    initialNow: Instant = Instant.parse("2026-12-30T22:00:00Z"),
    private val zone: ZoneId = ZoneId.of("UTC")
) : ClockProvider {
    @Volatile
    var currentNow: Instant = initialNow
    override fun now(): Instant = currentNow
    override fun zoneId(): ZoneId = zone
}

class MutableMonotonicClock(initialMs: Long = 10_000L) : MonotonicClock {
    @Volatile
    var elapsedMs: Long = initialMs
    override fun elapsedRealtimeMs(): Long = elapsedMs
}

class FakeCredentialVault : CredentialVault {
    private val passwords = mutableMapOf<String, String>()
    val corruptedIds = mutableSetOf<String>()

    override suspend fun savePassword(cameraId: String, plainPassword: String) {
        corruptedIds.remove(cameraId)
        passwords[cameraId] = plainPassword
    }

    override suspend fun readPassword(cameraId: String): CredentialReadResult {
        if (cameraId in corruptedIds) {
            return CredentialReadResult.Corrupted(IllegalStateException("Simulated keystore error"))
        }
        val pwd = passwords[cameraId] ?: return CredentialReadResult.Missing
        return CredentialReadResult.Found(pwd)
    }

    override suspend fun deletePassword(cameraId: String) {
        passwords.remove(cameraId)
    }
}

class FakeCameraRepository(
    initialCameras: List<CameraConfig> = emptyList()
) : CameraRepository {
    private val _cameras = MutableStateFlow(initialCameras)
    override val cameras: Flow<List<CameraConfig>> = _cameras.asStateFlow()

    override suspend fun getAll(): List<CameraConfig> = _cameras.value

    override suspend fun getById(id: String): CameraConfig? =
        _cameras.value.firstOrNull { it.id == id }

    override suspend fun upsert(camera: CameraConfig, plainPassword: String?) {
        _cameras.update { list ->
            val filtered = list.filterNot { it.id == camera.id }
            (filtered + camera).sortedBy { it.sortOrder }
        }
    }

    override suspend fun setEnabled(cameraId: String, enabled: Boolean) {
        _cameras.update { list ->
            list.map { if (it.id == cameraId) it.copy(enabled = enabled) else it }
        }
    }

    override suspend fun updateClockOffset(cameraId: String, offsetMs: Long) {
        _cameras.update { list ->
            list.map { if (it.id == cameraId) it.copy(clockOffsetMs = offsetMs) else it }
        }
    }

    override suspend fun updatePtzTimeoutSupported(cameraId: String, supported: Boolean) {
        _cameras.update { list ->
            list.map { if (it.id == cameraId) it.copy(ptzTimeoutSupported = supported) else it }
        }
    }

    override suspend fun markRequiresPasswordReentry(cameraId: String, required: Boolean) {
        _cameras.update { list ->
            list.map { if (it.id == cameraId) it.copy(requiresPasswordReentry = required) else it }
        }
    }

    override suspend fun delete(cameraId: String) {
        _cameras.update { list -> list.filterNot { it.id == cameraId } }
    }
}

class FakeScheduleRepository(
    initialSchedules: List<CameraSchedule> = emptyList()
) : ScheduleRepository {
    private val _schedules = MutableStateFlow(initialSchedules)
    override val schedules: Flow<List<CameraSchedule>> = _schedules.asStateFlow()

    override fun schedulesForCamera(cameraId: String): Flow<List<CameraSchedule>> =
        _schedules.map { list -> list.filter { it.cameraId == cameraId } }

    override suspend fun getAll(): List<CameraSchedule> = _schedules.value

    override suspend fun upsert(schedule: CameraSchedule) {
        _schedules.update { list ->
            list.filterNot { it.id == schedule.id } + schedule
        }
    }

    override suspend fun setEnabled(scheduleId: String, enabled: Boolean) {
        _schedules.update { list ->
            list.map { if (it.id == scheduleId) it.copy(enabled = enabled) else it }
        }
    }

    override suspend fun delete(scheduleId: String) {
        _schedules.update { list -> list.filterNot { it.id == scheduleId } }
    }
}

class FakeAlertLogRepository : AlertLogRepository {
    private val _logs = MutableStateFlow<List<AlertLogEntry>>(emptyList())
    private var nextId = 1L

    override fun observeLogs(limit: Int): Flow<List<AlertLogEntry>> =
        _logs.map { it.take(limit) }

    fun snapshot(): List<AlertLogEntry> = _logs.value

    override suspend fun append(entry: AlertLogEntry, maxEntries: Int, retentionDays: Int) {
        _logs.update { current ->
            val withId = entry.copy(id = nextId++)
            (listOf(withId) + current).take(maxEntries)
        }
    }

    override suspend fun clearAll() {
        _logs.value = emptyList()
    }
}

class FakeUserPreferencesRepository(
    initial: UserPreferences = UserPreferences()
) : UserPreferencesRepository {
    private val _prefs = MutableStateFlow(initial)
    override val preferences: Flow<UserPreferences> = _prefs.asStateFlow()

    override suspend fun current(): UserPreferences = _prefs.value

    override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
        _prefs.update(transform)
    }
}

class FakeStreamPlayer(
    private val cameraId: String
) : StreamPlayer {
    private val _diagnostics = MutableStateFlow(
        PlayerDiagnostics(
            cameraId = cameraId,
            activeTier = ResolvedStreamTier.SD_SUB,
            state = PlayerPlaybackState.IDLE
        )
    )
    override val diagnostics: StateFlow<PlayerDiagnostics> = _diagnostics.asStateFlow()

    var playCount = 0
    var stopAndReleaseCount = 0
    var lastAudioEnabled = false
    var lastMuted = true
    var activeRecordingSink: RecordingSink? = null
    val events = CopyOnWriteArrayList<String>()

    override fun attachSurface(surfaceHandle: Any) {
        events.add("attachSurface:$cameraId")
    }

    override fun detachSurface() {
        events.add("detachSurface:$cameraId")
    }

    override fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean) {
        playCount++
        lastAudioEnabled = audioEnabled
        lastMuted = muted
        events.add("play:$cameraId:$tier:muted=$muted")
        _diagnostics.value = PlayerDiagnostics(
            cameraId = cameraId,
            activeTier = tier,
            state = PlayerPlaybackState.PLAYING,
            isMuted = muted
        )
    }

    override fun setAudioMode(audioEnabled: Boolean, muted: Boolean) {
        lastAudioEnabled = audioEnabled
        lastMuted = muted
        events.add("setAudioMode:$cameraId:audio=$audioEnabled:muted=$muted")
        _diagnostics.update { it.copy(isMuted = muted) }
    }

    override fun startRecording(sink: RecordingSink): Result<Unit> {
        activeRecordingSink = sink
        events.add("startRecording:$cameraId")
        _diagnostics.update { it.copy(isRecording = true) }
        return Result.success(Unit)
    }

    override suspend fun stopRecording(): Result<String?> {
        val sink = activeRecordingSink
        activeRecordingSink = null
        sink?.markComplete()
        sink?.close()
        events.add("stopRecording:$cameraId")
        _diagnostics.update { it.copy(isRecording = false) }
        return Result.success(sink?.displayName)
    }

    override fun stopAndRelease() {
        stopAndReleaseCount++
        events.add("stopAndRelease:$cameraId")
        _diagnostics.update { it.copy(state = PlayerPlaybackState.STOPPED, isMuted = true) }
    }
}

class FakeStreamPlayerFactory : StreamPlayerFactory {
    val playersByCamera = mutableMapOf<String, FakeStreamPlayer>()
    val allEvents = CopyOnWriteArrayList<String>()

    override fun create(cameraId: String): StreamPlayer {
        val player = object : StreamPlayer by FakeStreamPlayer(cameraId) {}
        val concrete = FakeStreamPlayer(cameraId)
        playersByCamera[cameraId] = concrete
        return object : StreamPlayer {
            override val diagnostics: StateFlow<PlayerDiagnostics> = concrete.diagnostics
            override fun attachSurface(surfaceHandle: Any) {
                concrete.attachSurface(surfaceHandle)
                allEvents.add("attachSurface:$cameraId")
            }

            override fun detachSurface() {
                concrete.detachSurface()
                allEvents.add("detachSurface:$cameraId")
            }

            override fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean) {
                concrete.play(uri, tier, audioEnabled, muted)
                allEvents.add("play:$cameraId")
            }

            override fun setAudioMode(audioEnabled: Boolean, muted: Boolean) {
                concrete.setAudioMode(audioEnabled, muted)
                allEvents.add("mute:$cameraId:$muted")
            }

            override fun startRecording(sink: RecordingSink): Result<Unit> {
                allEvents.add("startRecording:$cameraId")
                return concrete.startRecording(sink)
            }

            override suspend fun stopRecording(): Result<String?> {
                allEvents.add("stopRecording:$cameraId")
                return concrete.stopRecording()
            }

            override fun stopAndRelease() {
                concrete.stopAndRelease()
                allEvents.add("stopAndRelease:$cameraId")
            }
        }
    }
}

class FakeMediaStoreBridge : MediaStoreBridge {
    val finalizedNames = CopyOnWriteArrayList<String>()
    val abortedNames = CopyOnWriteArrayList<String>()

    override fun insertPendingImage(displayName: String, relativePath: String): android.net.Uri? = null
    override fun openOutputStream(uri: android.net.Uri): OutputStream = ByteArrayOutputStream()
    override fun markNotPending(uri: android.net.Uri) = Unit
    override fun delete(uri: android.net.Uri) = Unit
    override fun sweepOrphanedPending(olderThanEpochSeconds: Long): Int = 0

    override fun createRecordingSink(displayName: String, relativePath: String): RecordingSink =
        object : RecordingSink {
            override val displayName: String = displayName
            override fun openFileDescriptor(): Any = Unit
            override suspend fun markComplete() {
                finalizedNames.add(displayName)
            }
            override suspend fun abortAndDelete() {
                abortedNames.add(displayName)
            }
            override fun close() = Unit
        }
}

class TestAppContainer(
    context: Context,
    override val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    val mainDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    val testClock: MutableClockProvider = MutableClockProvider(),
    val testMonotonicClock: MutableMonotonicClock = MutableMonotonicClock(),
    override val lanPolicy: LanPolicy = LanPolicy(allowLoopbackForTesting = true),
    initialCameras: List<CameraConfig> = listOf(defaultNurseryCamera()),
    initialSchedules: List<CameraSchedule> = listOf(defaultAllDaySchedule("cam_1")),
    initialPrefs: UserPreferences = UserPreferences(),
    val fakeStreamPlayerFactory: FakeStreamPlayerFactory = FakeStreamPlayerFactory(),
    val fakeMediaStoreBridge: FakeMediaStoreBridge = FakeMediaStoreBridge(),
    val baseHttpClient: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build(),
    var isActivityStartedFlag: Boolean = false,
    var missingCriticalSetup: Boolean = false,
    externalSettingsTtlMs: Long = 80L
) : AppContainer {
    private val appContext = context.applicationContext

    override val clockProvider: ClockProvider = testClock
    override val monotonicClock: MonotonicClock = testMonotonicClock
    override val pullParserProvider: PullParserProvider = AndroidXmlPullParserProvider()
    override val multicastGuard: MulticastGuard = object : MulticastGuard {
        override suspend fun <T> withMulticastLock(
            tag: String,
            block: suspend (com.babycam.core.onvif.WifiNetworkBinding?) -> T
        ): T = block(null)
    }

    private val databaseLazy = lazy { BabyCamDatabase.createInMemory(appContext) }
    override val database: BabyCamDatabase by databaseLazy
    val fakeCredentialVault = FakeCredentialVault()
    override val credentialVault: CredentialVault = fakeCredentialVault

    val fakeCameraRepository = FakeCameraRepository(initialCameras)
    override val cameraRepository: CameraRepository = fakeCameraRepository

    val fakeScheduleRepository = FakeScheduleRepository(initialSchedules)
    override val scheduleRepository: ScheduleRepository = fakeScheduleRepository

    val fakeAlertLogRepository = FakeAlertLogRepository()
    override val alertLogRepository: AlertLogRepository = fakeAlertLogRepository

    val fakeUserPreferencesRepository = FakeUserPreferencesRepository(initialPrefs)
    override val userPreferencesRepository: UserPreferencesRepository = fakeUserPreferencesRepository

    override val configBackupManager: ConfigBackupManager by lazy {
        ConfigBackupManager(
            database = database,
            cameraRepository = cameraRepository,
            scheduleRepository = scheduleRepository,
            preferencesRepository = userPreferencesRepository,
            credentialVault = credentialVault,
            clockProvider = clockProvider,
            lanPolicy = lanPolicy
        )
    }

    override val onvifDiscoveryClient: OnvifDiscoveryClient by lazy {
        OnvifDiscoveryClient(multicastGuard, pullParserProvider, lanPolicy)
    }

    override val onvifMediaPtzClient: OnvifMediaPtzClient by lazy {
        OnvifMediaPtzClient(baseHttpClient, pullParserProvider, clockProvider, lanPolicy)
    }

    override val onvifEventSubscriber: OnvifEventSubscriber by lazy {
        OnvifEventSubscriber(
            mediaPtzClient = onvifMediaPtzClient,
            baseHttpClient = baseHttpClient,
            pullParserProvider = pullParserProvider,
            clockProvider = clockProvider,
            monotonicClock = monotonicClock,
            lanPolicy = lanPolicy
        )
    }

    override val scheduleEvaluator: ScheduleEvaluator = ScheduleEvaluator()
    override val tapoNotificationMatcher: TapoNotificationMatcher = TapoNotificationMatcher()
    override val wakeAlertStateMachine: WakeAlertStateMachine = WakeAlertStateMachine(monotonicClock)
    override val audioFocusController: AudioFocusController = AudioFocusController()

    override val rtspStreamManager: RtspStreamManager = RtspStreamManager(
        playerFactory = fakeStreamPlayerFactory,
        audioFocusController = audioFocusController,
        mainDispatcher = mainDispatcher,
        lanPolicy = lanPolicy,
        startupStaggerMs = 0L
    )

    override val mediaCaptureManager: MediaCaptureManager = MediaCaptureManager(
        context = appContext,
        streamManager = rtspStreamManager,
        ioDispatcher = mainDispatcher,
        clockProvider = clockProvider,
        monotonicClock = monotonicClock,
        storageSpaceChecker = StorageSpaceChecker { 500L * 1024L * 1024L },
        mediaStoreBridge = fakeMediaStoreBridge
    )

    override val wakeLauncher: WakeLauncher = WakeLauncher(
        context = appContext,
        applicationScope = applicationScope,
        monotonicClock = monotonicClock,
        isActivityStartedProvider = { isActivityStartedFlag },
        fullScreenWatchdogDelayMs = 50L,
        safetyCancelDelayMs = 200L,
        timeoutPokeHoldMs = 20L,
        ioDispatcher = mainDispatcher
    )

    override val displayMonitor: DisplayMonitor = DisplayMonitor(
        context = appContext,
        applicationScope = applicationScope,
        onScreenOffDetected = { alertCoordinator.onScreenOffDetected() },
        onWakeWatchdogExpired = { alertCoordinator.onWakeWatchdogExpired() },
        wakeWatchdogTimeoutMs = 150L
    )

    override val ptzController: PtzController = PtzController(
        applicationScope = applicationScope,
        cameraRepository = cameraRepository,
        credentialVault = credentialVault,
        onvifMediaPtzClient = onvifMediaPtzClient,
        monotonicClock = monotonicClock,
        heartbeatIntervalMs = 250L,
        deadManTimeoutMs = 800L
    )

    override val alertCoordinator: AlertCoordinator = AlertCoordinator(
        applicationScope = applicationScope,
        cameraRepository = cameraRepository,
        scheduleRepository = scheduleRepository,
        alertLogRepository = alertLogRepository,
        userPreferencesRepository = userPreferencesRepository,
        credentialVault = credentialVault,
        scheduleEvaluator = scheduleEvaluator,
        tapoNotificationMatcher = tapoNotificationMatcher,
        wakeAlertStateMachine = wakeAlertStateMachine,
        rtspStreamManager = rtspStreamManager,
        mediaCaptureManager = mediaCaptureManager,
        ptzController = ptzController,
        wakeLauncher = wakeLauncher,
        displayMonitor = displayMonitor,
        clockProvider = clockProvider,
        monotonicClock = monotonicClock,
        mainDispatcher = mainDispatcher,
        externalSettingsTtlMs = externalSettingsTtlMs
    )

    override val rootEntrypoint: BabyCamRootEntrypoint = PlaceholderBabyCamRootEntrypoint

    override fun hasMissingCriticalSetup(): Boolean = missingCriticalSetup

    fun close() {
        displayMonitor.stop()
        wakeLauncher.cancelWakeNotificationAndLocks()
        applicationScope.cancel()
        if (databaseLazy.isInitialized()) {
            runCatching { databaseLazy.value.close() }
        }
    }

    companion object {
        fun defaultNurseryCamera(
            id: String = "cam_1",
            displayName: String = "Nursery",
            enabled: Boolean = true,
            host: String = "192.168.1.50",
            onvifPort: Int = 2020,
            ptzSupported: Boolean = false
        ): CameraConfig = CameraConfig(
            id = id,
            displayName = displayName,
            enabled = enabled,
            host = host,
            onvifPort = onvifPort,
            username = "admin",
            hasStoredPassword = true,
            mainStreamUri = "rtsp://$host:554/stream1",
            subStreamUri = "rtsp://$host:554/stream2",
            ptzSupported = ptzSupported,
            ptzProfileToken = if (ptzSupported) "profile_1" else null,
            onvifMotionSupported = true
        )

        fun defaultAllDaySchedule(
            cameraId: String,
            id: String = "sched_$cameraId",
            enabled: Boolean = true,
            triggers: Set<TriggerType> = setOf(TriggerType.TAPO_BABY_CRY, TriggerType.ONVIF_MOTION)
        ): CameraSchedule = CameraSchedule(
            id = id,
            cameraId = cameraId,
            name = "24/7",
            enabled = enabled,
            activeDays = DayOfWeek.entries.toSet(),
            startTime = LocalTime.MIDNIGHT,
            endTime = LocalTime.MIDNIGHT,
            isAllDay = true,
            triggers = triggers
        )
    }
}

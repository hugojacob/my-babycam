/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.di

import android.content.Context
import com.babycam.coordinator.AlertCoordinator
import com.babycam.coordinator.PtzController
import com.babycam.core.alerts.ScheduleEvaluator
import com.babycam.core.alerts.TapoNotificationMatcher
import com.babycam.core.alerts.WakeAlertStateMachine
import com.babycam.core.data.backup.ConfigBackupManager
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.data.repository.DataStoreUserPreferencesRepository
import com.babycam.core.data.repository.RoomAlertLogRepository
import com.babycam.core.data.repository.RoomCameraRepository
import com.babycam.core.data.repository.RoomScheduleRepository
import com.babycam.core.data.security.AndroidKeystoreCredentialVault
import com.babycam.core.model.AlertLogRepository
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.CredentialVault
import com.babycam.core.model.MonotonicClock
import com.babycam.core.model.ScheduleRepository
import com.babycam.core.model.UserPreferencesRepository
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.onvif.MulticastGuard
import com.babycam.core.onvif.OnvifDiscoveryClient
import com.babycam.core.onvif.OnvifEventSubscriber
import com.babycam.core.onvif.OnvifMediaPtzClient
import com.babycam.core.onvif.PullParserProvider
import com.babycam.core.streaming.impl.AudioFocusController
import com.babycam.core.streaming.impl.Media3StreamPlayerFactory
import com.babycam.core.streaming.impl.MediaCaptureManager
import com.babycam.core.streaming.impl.RtspStreamManager
import com.babycam.ui.navigation.BabyCamRootEntrypoint
import com.babycam.ui.navigation.PlaceholderBabyCamRootEntrypoint
import com.babycam.wake.DisplayMonitor
import com.babycam.wake.WakeLauncher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

interface AppContainer {
    val applicationScope: CoroutineScope
    val clockProvider: ClockProvider
    val monotonicClock: MonotonicClock
    val lanPolicy: LanPolicy
    val pullParserProvider: PullParserProvider
    val multicastGuard: MulticastGuard
    val database: BabyCamDatabase
    val credentialVault: CredentialVault
    val cameraRepository: CameraRepository
    val scheduleRepository: ScheduleRepository
    val alertLogRepository: AlertLogRepository
    val userPreferencesRepository: UserPreferencesRepository
    val configBackupManager: ConfigBackupManager
    val onvifDiscoveryClient: OnvifDiscoveryClient
    val onvifMediaPtzClient: OnvifMediaPtzClient
    val onvifEventSubscriber: OnvifEventSubscriber
    val scheduleEvaluator: ScheduleEvaluator
    val tapoNotificationMatcher: TapoNotificationMatcher
    val wakeAlertStateMachine: WakeAlertStateMachine
    val rtspStreamManager: RtspStreamManager
    val mediaCaptureManager: MediaCaptureManager
    val audioFocusController: AudioFocusController
    val displayMonitor: DisplayMonitor
    val wakeLauncher: WakeLauncher
    val ptzController: PtzController
    val alertCoordinator: AlertCoordinator
    val rootEntrypoint: BabyCamRootEntrypoint

    fun hasMissingCriticalSetup(): Boolean = false
}

class DefaultAppContainer(
    context: Context,
    private val isActivityStartedProvider: () -> Boolean,
    override val rootEntrypoint: BabyCamRootEntrypoint = PlaceholderBabyCamRootEntrypoint
) : AppContainer {

    private val appContext = context.applicationContext
    private val criticalSetupChecker = AndroidCriticalSetupChecker(appContext)

    override val applicationScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val clockProvider: ClockProvider = AndroidClockProvider()
    override val monotonicClock: MonotonicClock = AndroidMonotonicClock()
    override val lanPolicy: LanPolicy = LanPolicy()
    override val pullParserProvider: PullParserProvider = AndroidXmlPullParserProvider()
    override val multicastGuard: MulticastGuard = AndroidMulticastGuard(appContext)

    override val database: BabyCamDatabase by lazy {
        BabyCamDatabase.createPersistent(appContext)
    }

    override val credentialVault: CredentialVault by lazy {
        AndroidKeystoreCredentialVault(database.cameraCredentialDao())
    }

    override val cameraRepository: CameraRepository by lazy {
        RoomCameraRepository(
            database = database,
            cameraDao = database.cameraDao(),
            credentialVault = credentialVault
        )
    }

    override val scheduleRepository: ScheduleRepository by lazy {
        RoomScheduleRepository(database.cameraScheduleDao())
    }

    override val alertLogRepository: AlertLogRepository by lazy {
        RoomAlertLogRepository(
            database = database,
            alertLogDao = database.alertLogDao(),
            clockProvider = clockProvider
        )
    }

    override val userPreferencesRepository: UserPreferencesRepository by lazy {
        DataStoreUserPreferencesRepository(
            dataStore = DataStoreUserPreferencesRepository.createDataStore(
                context = appContext,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            )
        )
    }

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

    private val baseHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    override val onvifDiscoveryClient: OnvifDiscoveryClient by lazy {
        OnvifDiscoveryClient(
            multicastGuard = multicastGuard,
            pullParserProvider = pullParserProvider,
            lanPolicy = lanPolicy
        )
    }

    override val onvifMediaPtzClient: OnvifMediaPtzClient by lazy {
        OnvifMediaPtzClient(
            baseHttpClient = baseHttpClient,
            pullParserProvider = pullParserProvider,
            clockProvider = clockProvider,
            lanPolicy = lanPolicy
        )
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

    override val rtspStreamManager: RtspStreamManager by lazy {
        RtspStreamManager(
            playerFactory = Media3StreamPlayerFactory(
                context = appContext,
                audioFocusController = audioFocusController,
                monotonicClock = monotonicClock,
                lanPolicy = lanPolicy
            ),
            audioFocusController = audioFocusController,
            lanPolicy = lanPolicy
        )
    }

    override val mediaCaptureManager: MediaCaptureManager by lazy {
        MediaCaptureManager(
            context = appContext,
            streamManager = rtspStreamManager,
            clockProvider = clockProvider,
            monotonicClock = monotonicClock
        )
    }

    override val wakeLauncher: WakeLauncher by lazy {
        WakeLauncher(
            context = appContext,
            applicationScope = applicationScope,
            monotonicClock = monotonicClock,
            isActivityStartedProvider = isActivityStartedProvider
        )
    }

    override val displayMonitor: DisplayMonitor by lazy {
        DisplayMonitor(
            context = appContext,
            applicationScope = applicationScope,
            onScreenOffDetected = { alertCoordinator.onScreenOffDetected() },
            onWakeWatchdogExpired = { alertCoordinator.onWakeWatchdogExpired() }
        )
    }

    override val ptzController: PtzController by lazy {
        PtzController(
            applicationScope = applicationScope,
            cameraRepository = cameraRepository,
            credentialVault = credentialVault,
            onvifMediaPtzClient = onvifMediaPtzClient,
            monotonicClock = monotonicClock
        )
    }

    override val alertCoordinator: AlertCoordinator by lazy {
        AlertCoordinator(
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
            monotonicClock = monotonicClock
        )
    }

    override fun hasMissingCriticalSetup(): Boolean = criticalSetupChecker.hasMissingCriticalSetup()
}

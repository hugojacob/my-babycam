/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.babycam.BabyCamApplication
import com.babycam.TestAppContainer
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.data.backup.ImportMode
import com.babycam.core.model.AlertLogEntry
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.StreamQualityMode
import com.babycam.core.model.TriggerType
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.onvif.PullPointHealth
import java.io.File
import java.net.InetAddress
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewModelsUnitTest {

    private lateinit var app: BabyCamApplication
    private lateinit var container: TestAppContainer

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = ApplicationProvider.getApplicationContext()
        container = TestAppContainer(context = app)
    }

    @After
    fun tearDown() {
        container.close()
        Dispatchers.resetMain()
    }

    @Test
    fun setupChecklistViewModel_reflectsStayAwakeError_externalSettingsTtl_andPasswordReentry() = runBlocking {
        val fakeInspector = object : SetupSystemInspector {
            var stayAwakeOff = false
            var listenerOk = true
            var overlayOk = true
            var notifOk = true
            var fsiOk = true
            var batteryOk = true
            var dndOk = false

            override fun isStayAwakeWhileChargingOff() = stayAwakeOff
            override fun screenOffTimeoutMillis() = 120_000L
            override fun isNotificationListenerEnabled() = listenerOk
            override fun canDrawOverlays() = overlayOk
            override fun areNotificationsEnabled() = notifOk
            override fun canUseFullScreenIntent() = fsiOk
            override fun isIgnoringBatteryOptimizations() = batteryOk
            override fun isDndAllowingWakeups() = dndOk
        }

        container.fakeCameraRepository.markRequiresPasswordReentry("cam_1", true)
        val vm = SetupChecklistViewModel(
            alertCoordinator = container.alertCoordinator,
            cameraRepository = container.cameraRepository,
            systemInspector = fakeInspector,
            ioDispatcher = Dispatchers.Unconfined
        )

        val initialState = vm.uiState.first {
            it.isLoaded && it.items.isNotEmpty() && it.camerasRequiringPasswordReentry.isNotEmpty()
        }
        val stayAwakeRow = initialState.items.first { it.id == SetupChecklistRowId.STAY_AWAKE_WHILE_CHARGING }
        assertFalse(stayAwakeRow.isOk)
        assertTrue(stayAwakeRow.isCritical)
        assertTrue(initialState.hasCriticalMissing)
        assertEquals("2 minutes", initialState.screenTimeoutLabel)
        assertEquals(1, initialState.camerasRequiringPasswordReentry.size)
        assertTrue(initialState.notificationsEnabled)
        assertTrue(initialState.canUseFullScreenIntent)

        // 3-state notification permission tracking
        fakeInspector.notifOk = false
        fakeInspector.fsiOk = false
        vm.setShowNotificationRationale(true)
        vm.markNotificationPermissionAttempted()
        vm.refreshChecks()
        val permState = vm.uiState.first { !it.notificationsEnabled }
        assertTrue(permState.showNotificationRationaleDialog)
        assertTrue(permState.notificationPermissionAttempted)
        assertFalse(permState.canUseFullScreenIntent)

        // External settings launch sets 2-minute TTL on AlertCoordinator
        vm.onExternalSettingsLaunch()
        assertNotNull(container.alertCoordinator.state.value.awaitingExternalSettingsUntilElapsedMs)

        // Fixing Stay Awake & notification flags and refreshing clears critical missing flag
        fakeInspector.stayAwakeOff = true
        fakeInspector.notifOk = true
        fakeInspector.fsiOk = true
        vm.setShowNotificationRationale(false)
        vm.refreshChecks()
        val updatedState = vm.uiState.first { !it.hasCriticalMissing }
        assertTrue(updatedState.items.first { it.id == SetupChecklistRowId.STAY_AWAKE_WHILE_CHARGING }.isOk)
    }

    @Test
    fun addEditCameraViewModel_validatesLanIp_andProbesOnvifProfiles() = runBlocking {
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val host = "127.0.0.1"
            val port = server.port
            val dateXml = """
                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
                  <s:Body><tds:GetSystemDateAndTimeResponse><tds:SystemDateAndTime>
                    <tt:UTCDateTime><tt:Time><tt:Hour>22</tt:Hour><tt:Minute>0</tt:Minute><tt:Second>0</tt:Second></tt:Time>
                    <tt:Date><tt:Year>2026</tt:Year><tt:Month>12</tt:Month><tt:Day>30</tt:Day></tt:Date></tt:UTCDateTime>
                  </tds:SystemDateAndTime></tds:GetSystemDateAndTimeResponse></s:Body>
                </s:Envelope>
            """.trimIndent()
            val servicesXml = """
                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl">
                  <s:Body><tds:GetServicesResponse>
                    <tds:Service><tds:Namespace>http://www.onvif.org/ver10/media/wsdl</tds:Namespace><tds:XAddr>http://$host:$port/onvif/media</tds:XAddr></tds:Service>
                    <tds:Service><tds:Namespace>http://www.onvif.org/ver20/ptz/wsdl</tds:Namespace><tds:XAddr>http://$host:$port/onvif/ptz</tds:XAddr></tds:Service>
                  </tds:GetServicesResponse></s:Body>
                </s:Envelope>
            """.trimIndent()
            val profilesXml = """
                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
                  <s:Body><trt:GetProfilesResponse>
                    <trt:Profiles token="prof_hd"><tt:VideoEncoderConfiguration><tt:Resolution><tt:Width>1920</tt:Width><tt:Height>1080</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration><tt:PTZConfiguration token="ptz_1"/></trt:Profiles>
                    <trt:Profiles token="prof_sd"><tt:VideoEncoderConfiguration><tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration></trt:Profiles>
                  </trt:GetProfilesResponse></s:Body>
                </s:Envelope>
            """.trimIndent()
            val mainUriXml = """
                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
                  <s:Body><trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>rtsp://$host:554/stream1</tt:Uri></trt:MediaUri></trt:GetStreamUriResponse></s:Body>
                </s:Envelope>
            """.trimIndent()
            val subUriXml = """
                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
                  <s:Body><trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>rtsp://$host:554/stream2</tt:Uri></trt:MediaUri></trt:GetStreamUriResponse></s:Body>
                </s:Envelope>
            """.trimIndent()
            val ptzOptsXml = """
                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
                  <s:Body><tptz:GetConfigurationOptionsResponse><tptz:PTZConfigurationOptions><tt:PTZTimeout><tt:Min>PT1S</tt:Min><tt:Max>PT10S</tt:Max></tt:PTZTimeout></tptz:PTZConfigurationOptions></tptz:GetConfigurationOptionsResponse></s:Body>
                </s:Envelope>
            """.trimIndent()

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val reqBody = request.body.readUtf8()
                    val resp = when {
                        reqBody.contains("GetSystemDateAndTime") -> dateXml
                        reqBody.contains("GetServices") -> servicesXml
                        reqBody.contains("GetProfiles") -> profilesXml
                        reqBody.contains("GetStreamUri") && reqBody.contains("prof_hd") -> mainUriXml
                        reqBody.contains("GetStreamUri") -> subUriXml
                        reqBody.contains("GetConfigurationOptions") -> ptzOptsXml
                        else -> dateXml
                    }
                    return MockResponse().setResponseCode(200).setBody(resp)
                }
            }

            // Strict LAN policy (no loopback) rejects DNS/WAN on save
            val strictVm = AddEditCameraViewModel(
                editCameraId = null,
                cameraRepository = container.cameraRepository,
                credentialVault = container.credentialVault,
                onvifDiscoveryClient = container.onvifDiscoveryClient,
                onvifMediaPtzClient = container.onvifMediaPtzClient,
                lanPolicy = LanPolicy(allowLoopbackForTesting = false)
            )
            strictVm.updateDisplayName("Nursery")
            strictVm.updateHost("evil.example.com")
            strictVm.save()
            assertNotNull(strictVm.uiState.value.validationError)
            assertFalse(strictVm.uiState.value.savedSuccessfully)

            // Test-allowed LAN policy probes mock server & saves camera cleanly
            val vm = AddEditCameraViewModel(
                editCameraId = null,
                cameraRepository = container.cameraRepository,
                credentialVault = container.credentialVault,
                onvifDiscoveryClient = container.onvifDiscoveryClient,
                onvifMediaPtzClient = container.onvifMediaPtzClient,
                lanPolicy = container.lanPolicy
            )
            vm.updateDisplayName("Playroom")
            vm.updateHost(host)
            vm.updatePort(port.toString())
            vm.updateUsername("admin")
            vm.updatePassword("pass123")
            vm.testOnvifAndFetchProfiles()
            repeat(100) {
                if (!vm.uiState.value.isTestingOnvif && vm.uiState.value.probeStatusMessage != null) return@repeat
                delay(30L)
            }

            val probed = vm.uiState.value
            assertFalse("Probe failed: ${probed.probeStatusMessage}", probed.probeIsError)
            assertTrue(probed.ptzSupported)
            assertEquals("rtsp://$host:554/stream1", probed.mainStreamUri)
            assertEquals("rtsp://$host:554/stream2", probed.subStreamUri)

            vm.save()
            delay(60L)
            assertTrue(vm.uiState.value.savedSuccessfully)
            val all = container.cameraRepository.getAll()
            assertTrue(all.any { it.displayName == "Playroom" && it.ptzSupported })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun schedulesViewModel_validatesIdenticalTimes_andProjectsOvernightCoverage() = runBlocking {
        container.testClock.currentNow = Instant.parse("2026-12-30T22:00:00Z")
        container.fakeScheduleRepository.delete("sched_cam_1")
        val overnight = CameraSchedule(
            id = "s_night",
            cameraId = "cam_1",
            name = "Night",
            enabled = true,
            activeDays = setOf(DayOfWeek.WEDNESDAY),
            startTime = LocalTime.of(21, 0),
            endTime = LocalTime.of(7, 0),
            isAllDay = false,
            triggers = setOf(TriggerType.TAPO_BABY_CRY)
        )
        container.fakeScheduleRepository.upsert(overnight)

        val vm = SchedulesViewModel(
            initialCameraId = "cam_1",
            cameraRepository = container.cameraRepository,
            scheduleRepository = container.scheduleRepository,
            scheduleEvaluator = container.scheduleEvaluator,
            clockProvider = container.clockProvider
        )
        val state = vm.uiState.first { it.selectedCameraSchedules.isNotEmpty() }
        assertTrue(state.isArmedNow)
        val wedRow = state.weeklyCoverage.first { it.dayOfWeek == DayOfWeek.WEDNESDAY }
        val thuRow = state.weeklyCoverage.first { it.dayOfWeek == DayOfWeek.THURSDAY }
        assertEquals(listOf(CoverageSegment(21 * 60, 1440, CoverageMode.CRY, "s_night")), wedRow.segments)
        assertEquals(listOf(CoverageSegment(0, 7 * 60, CoverageMode.CRY, "s_night")), thuRow.segments)

        // Identical start & end time without isAllDay fails validation
        vm.openNewSchedule(LocalTime.of(20, 0), LocalTime.of(20, 0), DayOfWeek.FRIDAY)
        vm.updateDraft { it.copy(name = "Invalid Identical") }
        vm.saveDraft()
        assertNotNull(vm.uiState.value.editorDraft?.validationError)

        // Turning on isAllDay allows saving
        vm.updateDraft { it.copy(isAllDay = true) }
        vm.saveDraft()
        delay(40L)
        assertNull(vm.uiState.value.editorDraft)
        assertEquals(2, container.scheduleRepository.getAll().size)
    }

    @Test
    fun alertLogViewModel_filters_clears_andPreviewsGenericKeywordWarning() = runBlocking {
        container.fakeAlertLogRepository.append(
            AlertLogEntry(
                timestampMs = 1_000L,
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = null,
                cameraNameSnapshot = null,
                scheduleId = null,
                outcome = AlertOutcome.UNMATCHED_TAPO_NOTIFICATION,
                reasonDetail = "No cry keyword matched",
                rawTitle = "Tapo",
                rawText = "Front Door: Motion detected",
                rawBigText = null,
                rawSubText = null,
                rawTextLinesJson = null
            ),
            maxEntries = 100,
            retentionDays = 30
        )
        container.fakeAlertLogRepository.append(
            AlertLogEntry(
                timestampMs = 2_000L,
                triggerType = TriggerType.TAPO_BABY_CRY,
                cameraId = "cam_1",
                cameraNameSnapshot = "Nursery",
                scheduleId = "sched_cam_1",
                outcome = AlertOutcome.WOKE_SCREEN,
                reasonDetail = "Matched Nursery",
                rawTitle = "Tapo",
                rawText = "Nursery: Llanto de bebé",
                rawBigText = null,
                rawSubText = null,
                rawTextLinesJson = null
            ),
            maxEntries = 100,
            retentionDays = 30
        )

        val vm = AlertLogViewModel(
            alertLogRepository = container.alertLogRepository,
            cameraRepository = container.cameraRepository,
            tapoNotificationMatcher = container.tapoNotificationMatcher
        )

        val allState = vm.uiState.first { it.allEntriesCount == 2 }
        assertEquals(2, allState.filteredEntries.size)

        vm.selectFilter(AlertLogFilter.UNMATCHED)
        delay(20L)
        assertEquals(1, vm.uiState.value.filteredEntries.size)

        // Open picker on the Tapo entry; "Tapo" matches both entries including non-cry Motion -> warning!
        val entry = vm.uiState.value.filteredEntries.first()
        vm.openTextPicker(entry)
        assertNotNull(vm.uiState.value.pickerState?.preview?.warning)

        // Apply specific phrase as cry keyword
        vm.selectPickerText("Llanto de bebé")
        vm.selectTargetCamera("cam_1")
        vm.applyAsCryKeyword()
        delay(40L)
        val updatedCam = container.cameraRepository.getById("cam_1")!!
        assertTrue("Llanto de bebé" in updatedCam.tapoKeywords)

        // Clear all logs
        vm.confirmClearLog()
        delay(30L)
        assertEquals(0, vm.uiState.value.allEntriesCount)
    }

    @Test
    fun globalSettingsViewModel_clampsDebounce_andExportsImportsEncryptedBackup() = runBlocking {
        // Use in-memory DB seeded with cam_1 for ConfigBackupManager
        container.cameraRepository.upsert(TestAppContainer.defaultNurseryCamera(), "cam_secret")
        container.fakeCredentialVault.savePassword("cam_1", "cam_secret")

        var monitoringCallbackValue: Boolean? = null
        val vm = GlobalSettingsViewModel(
            userPreferencesRepository = container.userPreferencesRepository,
            cameraRepository = container.cameraRepository,
            configBackupManager = container.configBackupManager,
            alertCoordinator = container.alertCoordinator,
            systemInspector = object : SetupSystemInspector {
                override fun isStayAwakeWhileChargingOff() = true
                override fun screenOffTimeoutMillis() = 60_000L
                override fun isNotificationListenerEnabled() = true
                override fun canDrawOverlays() = true
                override fun areNotificationsEnabled() = true
                override fun canUseFullScreenIntent() = true
                override fun isIgnoringBatteryOptimizations() = true
                override fun isDndAllowingWakeups() = true
            },
            onMonitoringToggled = { monitoringCallbackValue = it },
            ioDispatcher = Dispatchers.Unconfined
        )

        val collectJob = launch { vm.uiState.collect {} }
        try {
            assertEquals("1 minute", vm.uiState.first { it.screenTimeoutLabel == "1 minute" }.screenTimeoutLabel)
            vm.setTriggerDebounceSeconds(120)
            vm.setMonitoringEnabled(false)
            delay(40L)
            assertEquals(60, container.userPreferencesRepository.current().triggerDebounceSeconds)
            assertEquals(false, monitoringCallbackValue)

            // Encrypted export + passphrase-gated import preview via SAF Uri on ioDispatcher
            val tempFile = File.createTempFile("babycam_backup_test", ".json", app.cacheDir)
            try {
                val uri = Uri.fromFile(tempFile)
                vm.setIncludeEncryptedPasswords(true)
                vm.updateExportPassphrase("nanny-pass-123")
                vm.exportToUri(app.contentResolver, uri)
                vm.uiState.first { !it.isBusy && it.statusMessage == "Encrypted backup exported" }

                val exportedJson = tempFile.readText(Charsets.UTF_8)
                assertTrue(exportedJson.contains("ENCRYPTED_AES_GCM"))

                vm.importFromUri(app.contentResolver, uri)
                vm.uiState.first { it.needsImportPassphrase }

                vm.updateImportPassphrase("nanny-pass-123")
                vm.submitImportPassphrase()
                vm.uiState.first { it.importPreview != null }

                vm.applyImport(ImportMode.MERGE)
                val resultState = vm.uiState.first { it.lastImportResult != null }
                assertEquals(1, resultState.lastImportResult?.importedCamerasCount)
            } finally {
                tempFile.delete()
            }
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun liveMonitorViewModel_pinsAlertingCamerasInOver6Split_andLocksQualityWhileRecording() = runBlocking {
        val cams = (1..7).map { i ->
            TestAppContainer.defaultNurseryCamera(id = "cam_$i", displayName = "Cam $i", host = "192.168.1.${50 + i}")
        }
        val testC = TestAppContainer(
            context = app,
            initialCameras = cams,
            initialSchedules = cams.map { TestAppContainer.defaultAllDaySchedule(it.id) }
        )
        try {
            testC.isActivityStartedFlag = true
            testC.displayMonitor.handleDisplayStateTransition(android.view.Display.STATE_ON)

            val vm = LiveMonitorViewModel(
                alertCoordinator = testC.alertCoordinator,
                cameraRepository = testC.cameraRepository,
                userPreferencesRepository = testC.userPreferencesRepository,
                rtspStreamManager = testC.rtspStreamManager,
                mediaCaptureManager = testC.mediaCaptureManager,
                ptzController = testC.ptzController,
                monotonicClock = testC.monotonicClock
            )

            testC.alertCoordinator.onActivityVisibleChanged(true)
            testC.alertCoordinator.dispatch(
                WakeAlertAction.UserOpenManual(enabledCameraIds = cams.map { it.id })
            )
            testC.alertCoordinator.dispatch(
                WakeAlertAction.AlertEligible(
                    cameraId = "cam_7",
                    triggerType = TriggerType.TAPO_BABY_CRY,
                    enabledCameraIds = cams.map { it.id }
                )
            )
            delay(80L)

            val state = vm.uiState.first { it.splitOrderedCameras.size == 7 }
            assertEquals(LayoutMode.SPLIT, state.wakeState.layoutMode)
            // Alerting cam_7 pinned to top of >6 split grid!
            assertEquals("cam_7", state.splitOrderedCameras.first().id)

            // Quality cycle works when not recording
            vm.cycleQualityOverride("cam_7")
            delay(30L)
            assertEquals(StreamQualityMode.FORCED_SD, vm.uiState.value.wakeState.qualityOverrides["cam_7"])

            // While recording, tier is locked and cycleQualityOverride emits lock message instead of changing tier
            testC.mediaCaptureManager.startRecording("cam_7", "Cam 7")
            delay(50L)
            vm.cycleQualityOverride("cam_7")
            delay(30L)
            assertEquals(StreamQualityMode.FORCED_SD, vm.uiState.value.wakeState.qualityOverrides["cam_7"])
            assertEquals("Quality locked while recording", vm.uiState.value.statusMessage)
        } finally {
            testC.close()
        }
    }

    @Test
    fun cameraListViewModel_formatsAllHealthStates_sortOrder_andMutatesCameras() = runBlocking {
        val cams = listOf(
            TestAppContainer.defaultNurseryCamera(id = "cam_b", displayName = "B", host = "192.168.1.51").copy(sortOrder = 2),
            TestAppContainer.defaultNurseryCamera(id = "cam_a", displayName = "A", host = "192.168.1.50").copy(sortOrder = 1),
            TestAppContainer.defaultNurseryCamera(id = "cam_disabled", displayName = "Off", enabled = false, host = "192.168.1.52").copy(sortOrder = 3),
            TestAppContainer.defaultNurseryCamera(id = "cam_reentry", displayName = "Reentry", host = "192.168.1.53").copy(sortOrder = 4, requiresPasswordReentry = true),
            TestAppContainer.defaultNurseryCamera(id = "cam_cry_only", displayName = "CryOnly", host = "192.168.1.54").copy(sortOrder = 5),
            TestAppContainer.defaultNurseryCamera(id = "cam_unsup", displayName = "Unsup", host = "192.168.1.55").copy(sortOrder = 6),
            TestAppContainer.defaultNurseryCamera(id = "cam_auth", displayName = "AuthErr", host = "192.168.1.56").copy(sortOrder = 7),
            TestAppContainer.defaultNurseryCamera(id = "cam_paused", displayName = "Paused", host = "192.168.1.57").copy(sortOrder = 8)
        )
        val schedules = listOf(
            TestAppContainer.defaultAllDaySchedule("cam_a"),
            TestAppContainer.defaultAllDaySchedule("cam_b"),
            TestAppContainer.defaultAllDaySchedule("cam_cry_only", triggers = setOf(TriggerType.TAPO_BABY_CRY)),
            TestAppContainer.defaultAllDaySchedule("cam_unsup"),
            TestAppContainer.defaultAllDaySchedule("cam_auth"),
            TestAppContainer.defaultAllDaySchedule("cam_paused")
        )
        val testC = TestAppContainer(
            context = app,
            initialCameras = cams,
            initialSchedules = schedules
        )
        try {
            testC.testMonotonicClock.elapsedMs = 25_000L
            testC.alertCoordinator.updatePullPointHealth("cam_a", PullPointHealth.Connected(lastPollElapsedMs = 20_000L))
            testC.alertCoordinator.updatePullPointHealth("cam_b", PullPointHealth.Reconnecting(attempt = 3, reason = "timeout"))
            testC.alertCoordinator.updatePullPointHealth("cam_unsup", PullPointHealth.Unsupported("ActionNotSupported"))
            testC.alertCoordinator.updatePullPointHealth("cam_auth", PullPointHealth.AuthOrClockError("401"))
            testC.alertCoordinator.updatePullPointHealth("cam_paused", PullPointHealth.Paused)

            val vm = CameraListViewModel(
                cameraRepository = testC.cameraRepository,
                scheduleRepository = testC.scheduleRepository,
                alertCoordinator = testC.alertCoordinator,
                monotonicClock = testC.monotonicClock
            )

            val state = vm.uiState.first { it.cameras.size == cams.size }
            // Sort order respected: cam_a (1) before cam_b (2)
            assertEquals(listOf("cam_a", "cam_b", "cam_disabled", "cam_reentry", "cam_cry_only", "cam_unsup", "cam_auth", "cam_paused"), state.cameras.map { it.camera.id })

            val byId = state.cameras.associateBy { it.camera.id }
            assertEquals("Motion alerts: Active (5s ago)", byId.getValue("cam_a").health.label)
            assertTrue(byId.getValue("cam_a").health.isHealthy)

            assertEquals("Motion alerts: Reconnecting (#3)", byId.getValue("cam_b").health.label)
            assertFalse(byId.getValue("cam_b").health.isHealthy)

            assertEquals("Camera disabled", byId.getValue("cam_disabled").health.label)
            assertFalse(byId.getValue("cam_disabled").health.isHealthy)

            assertEquals("Password re-entry needed", byId.getValue("cam_reentry").health.label)
            assertFalse(byId.getValue("cam_reentry").health.isHealthy)

            assertEquals("Cry alerts only (no motion)", byId.getValue("cam_cry_only").health.label)
            assertTrue(byId.getValue("cam_cry_only").health.isHealthy)

            assertEquals("Motion unsupported · use Tapo Cry", byId.getValue("cam_unsup").health.label)
            assertFalse(byId.getValue("cam_unsup").health.isHealthy)

            assertEquals("Auth/Clock error: 401", byId.getValue("cam_auth").health.label)
            assertFalse(byId.getValue("cam_auth").health.isHealthy)

            assertEquals("Motion alerts: Paused", byId.getValue("cam_paused").health.label)
            assertFalse(byId.getValue("cam_paused").health.isHealthy)

            vm.setCameraEnabled("cam_a", false)
            delay(30L)
            assertFalse(testC.cameraRepository.getById("cam_a")!!.enabled)

            vm.deleteCamera("cam_paused")
            delay(30L)
            assertNull(testC.cameraRepository.getById("cam_paused"))
        } finally {
            testC.close()
        }
    }
}

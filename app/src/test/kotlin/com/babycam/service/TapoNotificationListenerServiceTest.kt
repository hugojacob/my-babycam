/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.service

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.babycam.BabyCamApplication
import com.babycam.TestAppContainer
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.model.AlertOutcome
import com.babycam.core.model.UserPreferences
import java.io.File
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationListenerService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TapoNotificationListenerServiceTest {

    private lateinit var app: BabyCamApplication
    private lateinit var container: TestAppContainer
    private lateinit var service: TapoNotificationListenerService
    private lateinit var shadowNls: ShadowNotificationListenerService
    private val rebindCalls = mutableListOf<ComponentName>()

    @Before
    fun setUp() {
        ShadowNotificationListenerService.reset()
        app = ApplicationProvider.getApplicationContext()
        container = TestAppContainer(
            context = app,
            initialCameras = listOf(
                TestAppContainer.defaultNurseryCamera(id = "cam_1", displayName = "Nursery"),
                TestAppContainer.defaultNurseryCamera(id = "cam_2", displayName = "Bedroom", host = "192.168.1.51")
            ),
            initialSchedules = listOf(
                TestAppContainer.defaultAllDaySchedule("cam_1"),
                TestAppContainer.defaultAllDaySchedule("cam_2")
            )
        )
        app.overrideContainerForTesting(container)

        val controller = Robolectric.buildService(TapoNotificationListenerService::class.java)
        service = controller.create().get()
        service.containerOverride = container
        service.rebindBaseDelayMs = 20L
        service.rebindInvoker = { component ->
            rebindCalls.add(component)
            NotificationListenerService.requestRebind(component)
        }
        shadowNls = Shadows.shadowOf(service) as ShadowNotificationListenerService
        rebindCalls.clear()
    }

    @After
    fun tearDown() {
        container.close()
    }

    @Test
    @Config(sdk = [35], shadows = [ThrowingNlsShadow::class])
    fun runtimeNlsSpySubclass_throwsOnAnyMutation_andVerifiesZeroMutationsAcrossLifecycle(): Unit = runBlocking {
        val spyController = Robolectric.buildService(RuntimeSpyTapoNotificationListenerService::class.java)
        val spyService = spyController.create().get()
        spyService.containerOverride = container
        spyService.rebindBaseDelayMs = 20L
        spyService.rebindInvoker = { component -> rebindCalls.add(component) }

        val connectedAt = Instant.parse("2026-12-30T22:00:00Z")
        container.testClock.currentNow = connectedAt
        spyService.onListenerConnected()

        // 1. Matched Tapo cry notification
        val matchedSbn = buildSbn(
            packageName = "com.tplink.iot",
            id = 901,
            flags = 0,
            postTimeMs = connectedAt.toEpochMilli() + 1_000L,
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Nursery")
                putCharSequence(Notification.EXTRA_TEXT, "Baby Crying")
            }
        )
        spyService.onNotificationPosted(matchedSbn)
        delay(50L)

        // 2. Unmatched Tapo notification
        val unmatchedSbn = buildSbn(
            packageName = "com.tplink.iot",
            id = 902,
            flags = 0,
            postTimeMs = connectedAt.toEpochMilli() + 2_000L,
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Hallway")
                putCharSequence(Notification.EXTRA_TEXT, "Person Detected")
            }
        )
        spyService.onNotificationPosted(unmatchedSbn)
        delay(50L)

        // 3. Removal & disconnect
        spyService.onNotificationRemoved(matchedSbn)
        spyService.onListenerDisconnected()
        delay(40L)

        // Confirm ThrowingNlsShadow actually intercepts forbidden calls if attempted
        val threwOnCancel = runCatching { spyService.cancelNotification(matchedSbn.key) }.isFailure
        val threwOnCancelAll = runCatching { spyService.cancelAllNotifications() }.isFailure
        val threwOnSnooze = runCatching { spyService.snoozeNotification(matchedSbn.key, 5_000L) }.isFailure
        assertTrue(threwOnCancel && threwOnCancelAll && threwOnSnooze)

        spyController.destroy()
    }

    @Test
    fun tapoNotificationListener_neverCancelsOrModifiesTapoSbn_andWakesEvenWhenMonitorServiceStopped() = runBlocking {
        val connectedAt = Instant.parse("2026-12-30T22:00:00Z")
        container.testClock.currentNow = connectedAt
        service.onListenerConnected()

        val fixtureStream = javaClass.classLoader!!
            .getResourceAsStream("fixtures/tapo_sbn_bundle_dump.json")!!
        val rootJson = JSONObject(fixtureStream.bufferedReader().readText())
        val samples = rootJson.getJSONArray("samples")

        val singleCrySample = samples.getJSONObject(0)
        val extrasJson = singleCrySample.getJSONObject("extras")
        val bundle = Bundle().apply {
            putCharSequence(Notification.EXTRA_TITLE, extrasJson.getString("android.title"))
            putCharSequence(Notification.EXTRA_TEXT, extrasJson.getString("android.text"))
            putCharSequence(Notification.EXTRA_BIG_TEXT, extrasJson.getString("android.bigText"))
            putCharSequence(Notification.EXTRA_SUB_TEXT, extrasJson.getString("android.subText"))
        }

        val sbn = buildSbn(
            packageName = singleCrySample.getString("packageName"),
            id = 101,
            flags = singleCrySample.getInt("flags"),
            postTimeMs = connectedAt.toEpochMilli() + 1_000L,
            extras = bundle
        )

        // Seed active Tapo notification in ShadowNotificationListenerService and capture interruption filter
        shadowNls.addActiveNotification(sbn)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val filterBefore = nm.currentInterruptionFilter

        // BabyCamMonitorService is NOT started at all; AlertCoordinator still evaluates & wakes!
        service.onNotificationPosted(sbn)
        delay(80L)

        // Verify Tapo's status bar notification remains untouched & uncancelled
        val activeAfter = service.activeNotifications.orEmpty().map { it.key }
        assertTrue("Expected Tapo SBN key to remain active (E4)", sbn.key in activeAfter)
        assertEquals(filterBefore, nm.currentInterruptionFilter)

        assertEquals(
            MonitorLifecycleState.ALERT_FULLSCREEN,
            container.alertCoordinator.state.value.lifecycleState
        )
        assertEquals("cam_1", container.alertCoordinator.state.value.focusedCameraId)

        // Verify TapoNotificationListenerService source has zero forbidden mutation calls (E4)
        val sourceFile = File("src/main/kotlin/com/babycam/service/TapoNotificationListenerService.kt")
        if (sourceFile.exists()) {
            val codeLines = sourceFile.readLines()
                .filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") }
                .joinToString("\n")
            assertFalse(codeLines.contains("cancelNotification"))
            assertFalse(codeLines.contains("cancelAllNotifications"))
            assertFalse(codeLines.contains("snoozeNotification"))
            assertFalse(codeLines.contains("clearNotificationEffects"))
            assertFalse(codeLines.contains("setNotificationPolicy"))
        }
    }

    @Test
    fun extractBoundedNotification_capsExtrasAt512CharsAnd10Lines_withFallbackExtras() {
        val longStr = "A".repeat(700)
        val lines = (1..15).map { "Line $it: " + "B".repeat(600) }.toTypedArray()
        val extras = Bundle().apply {
            putCharSequence(Notification.EXTRA_CONVERSATION_TITLE, longStr)
            putCharSequence(Notification.EXTRA_TEXT, longStr)
            putCharSequence(Notification.EXTRA_BIG_TEXT, longStr)
            putCharSequence(Notification.EXTRA_SUMMARY_TEXT, longStr)
            putCharSequenceArray(Notification.EXTRA_TEXT_LINES, lines)
        }
        val sbn = buildSbn(
            packageName = "com.tplink.iot",
            id = 201,
            flags = 0,
            postTimeMs = 1_000_000L,
            extras = extras
        )

        val extracted = service.extractBoundedNotification(sbn)
        assertEquals(512, extracted.title!!.length)
        assertEquals(512, extracted.text!!.length)
        assertEquals(512, extracted.bigText!!.length)
        assertEquals(512, extracted.subText!!.length)
        assertEquals(10, extracted.textLines.size)
        assertTrue(extracted.textLines.all { it.length == 512 })
    }

    @Test
    fun ongoingAndGroupSummaryFiltered_andOptInSummaryLogsWithoutWake() = runBlocking {
        val connectedAt = Instant.parse("2026-12-30T22:00:00Z")
        container.testClock.currentNow = connectedAt
        service.onListenerConnected()

        val ongoingSbn = buildSbn(
            packageName = "com.tplink.iot",
            id = 301,
            flags = Notification.FLAG_ONGOING_EVENT,
            postTimeMs = connectedAt.toEpochMilli() + 500L,
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Nursery")
                putCharSequence(Notification.EXTRA_TEXT, "Baby Crying")
            }
        )
        service.onNotificationPosted(ongoingSbn)
        delay(50L)

        assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, container.alertCoordinator.state.value.lifecycleState)
        assertTrue(container.fakeAlertLogRepository.snapshot().isEmpty())

        val summarySbn = buildSbn(
            packageName = "com.tplink.iot",
            id = 302,
            flags = Notification.FLAG_GROUP_SUMMARY,
            postTimeMs = connectedAt.toEpochMilli() + 600L,
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Nursery")
                putCharSequence(Notification.EXTRA_TEXT, "Baby Crying")
            }
        )
        service.onNotificationPosted(summarySbn)
        delay(50L)
        assertTrue(container.fakeAlertLogRepository.snapshot().isEmpty())

        // Opt-in diagnostic logging logs summary as UNMATCHED without waking
        container.userPreferencesRepository.update { UserPreferences(logIgnoredTapoSummaries = true) }
        service.onNotificationPosted(summarySbn)
        delay(50L)

        assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, container.alertCoordinator.state.value.lifecycleState)
        val logs = container.fakeAlertLogRepository.snapshot()
        assertEquals(1, logs.size)
        assertEquals(AlertOutcome.UNMATCHED_TAPO_NOTIFICATION, logs.first().outcome)
    }

    @Test
    fun stalePreRebindNotificationDiscarded_andDisconnectSchedulesRebind() = runBlocking {
        val connectedAt = Instant.parse("2026-12-30T22:00:00Z")
        container.testClock.currentNow = connectedAt
        service.onListenerConnected()

        val staleSbn = buildSbn(
            packageName = "com.tplink.iot",
            id = 401,
            flags = 0,
            postTimeMs = connectedAt.toEpochMilli() - 10_000L,
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Nursery")
                putCharSequence(Notification.EXTRA_TEXT, "Baby Crying")
            }
        )
        service.onNotificationPosted(staleSbn)
        delay(50L)

        assertEquals(MonitorLifecycleState.IDLE_SCREEN_OFF, container.alertCoordinator.state.value.lifecycleState)

        service.onListenerDisconnected()
        delay(80L)
        assertEquals(1, rebindCalls.size)
        assertEquals(TapoNotificationListenerService::class.java.name, rebindCalls.first().className)
        assertEquals(1, ShadowNotificationListenerService.getRebindRequestCount())
    }

    private fun buildSbn(
        packageName: String,
        id: Int,
        flags: Int,
        postTimeMs: Long,
        extras: Bundle
    ): StatusBarNotification {
        val notification = Notification.Builder(app, "test_ch")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setExtras(extras)
            .build()
        notification.flags = flags
        return StatusBarNotification(
            packageName,
            packageName,
            id,
            null,
            Process.myUid(),
            0,
            0,
            notification,
            Process.myUserHandle(),
            postTimeMs
        )
    }

    class RuntimeSpyTapoNotificationListenerService : TapoNotificationListenerService()

    @Implements(NotificationListenerService::class)
    class ThrowingNlsShadow : ShadowNotificationListenerService() {
        @Implementation
        override fun cancelNotification(key: String?) {
            throw AssertionError("Forbidden cancelNotification(key) called at runtime")
        }

        @Implementation
        fun cancelNotification(pkg: String?, tag: String?, id: Int) {
            throw AssertionError("Forbidden cancelNotification(pkg, tag, id) called at runtime")
        }

        @Implementation
        override fun cancelAllNotifications() {
            throw AssertionError("Forbidden cancelAllNotifications() called at runtime")
        }

        @Implementation
        fun cancelNotifications(keys: Array<out String>?) {
            throw AssertionError("Forbidden cancelNotifications(keys) called at runtime")
        }

        @Implementation
        fun snoozeNotification(key: String?, durationMs: Long) {
            throw AssertionError("Forbidden snoozeNotification() called at runtime")
        }

        @Implementation
        override fun requestInterruptionFilter(interruptionFilter: Int) {
            throw AssertionError("Forbidden requestInterruptionFilter() called at runtime")
        }

        @Implementation
        override fun requestListenerHints(hints: Int) {
            throw AssertionError("Forbidden requestListenerHints() called at runtime")
        }
    }
}

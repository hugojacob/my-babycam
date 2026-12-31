/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.wake

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.babycam.BabyCamApplication
import com.babycam.MonitorActivity
import com.babycam.MutableMonotonicClock
import com.babycam.TestAppContainer
import com.babycam.core.alerts.MonitorLifecycleState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WakeLauncherTest {

    private lateinit var app: BabyCamApplication
    private lateinit var powerManager: PowerManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var monotonicClock: MutableMonotonicClock
    private val createdScopes = mutableListOf<CoroutineScope>()
    private val createdContainers = mutableListOf<TestAppContainer>()

    private fun newTestScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).also { createdScopes.add(it) }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        monotonicClock = MutableMonotonicClock()
        val defaultContainer = TestAppContainer(app).also { createdContainers.add(it) }
        app.overrideContainerForTesting(defaultContainer)
        powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ShadowPowerManager.reset()
    }

    @After
    fun tearDown() {
        createdScopes.forEach { it.cancel() }
        createdScopes.clear()
        createdContainers.forEach { it.close() }
        createdContainers.clear()
    }

    @Test
    fun ensureWakeChannel_createsSilentHighImportanceChannel_andNeverMutatesBrightnessOrKeepScreenOn() {
        val launcher = WakeLauncher(
            context = app,
            applicationScope = newTestScope(),
            monotonicClock = monotonicClock,
            isActivityStartedProvider = { false },
            ioDispatcher = Dispatchers.Unconfined
        )

        launcher.ensureWakeChannel()
        val channel = notificationManager.getNotificationChannel(WakeLauncher.WAKE_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel!!.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertFalse(channel.shouldShowLights())

        // Verify MonitorActivity never sets FLAG_KEEP_SCREEN_ON or custom screenBrightness
        val activity = Robolectric.buildActivity(MonitorActivity::class.java).create().start().get()
        val layoutParams = activity.window.attributes
        assertEquals(0, layoutParams.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        assertTrue(layoutParams.screenBrightness < 0f)
    }

    @Test
    fun launchWakeWhenScreenOff_neverAcquiresAcquireCausesWakeupBeforePostingFullScreenIntent() = runBlocking {
        Shadows.shadowOf(powerManager).setIsInteractive(false)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        var activityStarted = false
        val launcher = WakeLauncher(
            context = app,
            applicationScope = newTestScope(),
            monotonicClock = monotonicClock,
            isActivityStartedProvider = { activityStarted },
            fullScreenWatchdogDelayMs = 60L,
            safetyCancelDelayMs = 300L,
            timeoutPokeHoldMs = 20L,
            ioDispatcher = Dispatchers.Unconfined,
            canUseFullScreenIntentProvider = { true }
        )

        launcher.launchWake("cam_1", "Nursery")

        // Immediately after launchWake, notification is posted via fullScreenIntent,
        // and only CPU PARTIAL_WAKE_LOCK was acquired (NO ACQUIRE_CAUSES_WAKEUP yet).
        val shadowNm = Shadows.shadowOf(notificationManager)
        val posted = shadowNm.getNotification(WakeLauncher.WAKE_NOTIFICATION_ID)
        assertNotNull(posted)
        assertNotNull(posted.fullScreenIntent)

        val latestAtPost = ShadowPowerManager.getLatestWakeLock()
        assertNotNull(latestAtPost)
        val shadowLockAtPost = Shadows.shadowOf(latestAtPost)
        assertEquals("BabyCam:AlertCpuWake", shadowLockAtPost.tag)

        // When Activity gains window focus & display is ON, wake notification is cancelled cleanly
        activityStarted = true
        launcher.onActivityFocusChanged(hasWindowFocus = true, isDisplayOn = true)
        assertNull(shadowNm.getNotification(WakeLauncher.WAKE_NOTIFICATION_ID))
    }

    @Test
    fun launchWake_fallsBackAfterWatchdogIfActivityDidNotStart_andInteractivePokesTimeoutWithThrottle() = runBlocking {
        Shadows.shadowOf(powerManager).setIsInteractive(false)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val launcher = WakeLauncher(
            context = app,
            applicationScope = newTestScope(),
            monotonicClock = monotonicClock,
            isActivityStartedProvider = { false },
            fullScreenWatchdogDelayMs = 40L,
            safetyCancelDelayMs = 120L,
            timeoutPokeHoldMs = 20L,
            pokeThrottleMs = 1_000L,
            ioDispatcher = Dispatchers.Unconfined,
            canUseFullScreenIntentProvider = { true }
        )

        launcher.launchWake("cam_1", "Nursery")
        delay(65L)

        // Fallback display wakelock & startActivity should now have fired with valid wake token
        val fallbackLock = ShadowPowerManager.getLatestWakeLock()
        assertNotNull(fallbackLock)
        assertEquals("BabyCam:DisplayFallbackWake", Shadows.shadowOf(fallbackLock).tag)
        val nextStarted = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(nextStarted)
        assertTrue(nextStarted.getBooleanExtra(WakeLauncher.EXTRA_FROM_ALERT_WAKE, false))
        assertTrue(launcher.consumeWakeToken(nextStarted))
        assertFalse("Replay of consumed wake token must be rejected", launcher.consumeWakeToken(nextStarted))

        // Safety timer cancels notification even if onWindowFocusChanged never fires
        delay(100L)
        assertNull(Shadows.shadowOf(notificationManager).getNotification(WakeLauncher.WAKE_NOTIFICATION_ID))

        // Interactive mode pokes screen timeout using separate TimeoutPoke WakeLock & throttles within 1s
        Shadows.shadowOf(powerManager).setIsInteractive(true)
        launcher.pokeScreenTimeout()
        val firstPokeLock = ShadowPowerManager.getLatestWakeLock()
        assertNotNull(firstPokeLock)
        assertEquals("BabyCam:TimeoutPoke", Shadows.shadowOf(firstPokeLock).tag)
        val firstAcquireCount = Shadows.shadowOf(firstPokeLock).timesHeld
        delay(40L)
        assertFalse(firstPokeLock!!.isHeld)

        // Within 1_000 ms throttle window -> should NOT acquire again
        monotonicClock.elapsedMs += 300L
        launcher.pokeScreenTimeout()
        assertEquals(firstAcquireCount, Shadows.shadowOf(firstPokeLock).timesHeld)

        // Past 1_000 ms throttle window -> acquires again
        monotonicClock.elapsedMs += 800L
        launcher.pokeScreenTimeout()
        assertEquals(firstAcquireCount + 1, Shadows.shadowOf(firstPokeLock).timesHeld)
        delay(40L)
    }

    @Test
    fun monitorActivity_stripsSpoofedAlertExtras_andEntersSettingsGuardWhenCriticalSetupMissing() = runBlocking {
        val testContainer = TestAppContainer(
            context = app,
            mainDispatcher = Dispatchers.Unconfined,
            missingCriticalSetup = true
        ).also { createdContainers.add(it) }
        app.overrideContainerForTesting(testContainer)

        val spoofedIntent = Intent(app, MonitorActivity::class.java).apply {
            putExtra(WakeLauncher.EXTRA_FROM_ALERT_WAKE, true)
            putExtra(WakeLauncher.EXTRA_WAKE_TOKEN, "forged-token")
        }

        val controller = Robolectric.buildActivity(MonitorActivity::class.java, spoofedIntent)
        val activity = controller.create().start().get()
        activity.ioDispatcher = Dispatchers.Unconfined
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(40L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Spoofed wake extras must be stripped and missingCriticalSetup must force SETTINGS_GUARD (no streams)
        assertFalse(activity.intent.hasExtra(WakeLauncher.EXTRA_FROM_ALERT_WAKE))
        assertFalse(activity.intent.hasExtra(WakeLauncher.EXTRA_WAKE_TOKEN))
        assertEquals(
            MonitorLifecycleState.SETTINGS_GUARD,
            testContainer.alertCoordinator.state.value.lifecycleState
        )
        assertTrue(testContainer.fakeStreamPlayerFactory.playersByCamera.isEmpty())
    }
}

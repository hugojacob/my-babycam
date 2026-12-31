/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.annotation.VisibleForTesting
import com.babycam.di.AppContainer
import com.babycam.di.DefaultAppContainer
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class BabyCamApplication : Application() {

    private val startedMonitorActivities: MutableSet<Activity> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))

    @Volatile
    private var _container: AppContainer? = null

    val container: AppContainer
        get() = _container ?: synchronized(this) {
            _container ?: DefaultAppContainer(
                context = this,
                isActivityStartedProvider = ::isMonitorActivityStartedAndNotFinishing
            ).also { _container = it }
        }

    @VisibleForTesting
    internal var debugAlertTestReceiver: BroadcastReceiver? = null
        private set

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(activityTracker)

        val appContainer = container
        appContainer.wakeLauncher.ensureWakeChannel()
        appContainer.displayMonitor.start()
        appContainer.applicationScope.launch {
            runCatching { appContainer.mediaCaptureManager.sweepOrphanedPendingMedia() }
        }

        registerDebugReceiverIfDebuggable()
    }

    override fun onTerminate() {
        _container?.let { current ->
            current.displayMonitor.stop()
            current.applicationScope.cancel()
        }
        super.onTerminate()
    }

    @VisibleForTesting
    internal fun overrideContainerForTesting(testContainer: AppContainer) {
        val previous = _container
        if (previous != null && previous !== testContainer) {
            previous.displayMonitor.stop()
            previous.applicationScope.cancel()
        }
        _container = testContainer
    }

    @VisibleForTesting
    internal fun isMonitorActivityStartedAndNotFinishing(): Boolean =
        synchronized(startedMonitorActivities) {
            startedMonitorActivities.any { !it.isFinishing && !it.isDestroyed }
        }

    @VisibleForTesting
    internal fun registerDebugReceiverIfDebuggable(
        flags: Int = applicationInfo.flags
    ) {
        if ((flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 && debugAlertTestReceiver == null) {
            val receiver = runCatching {
                Class.forName(DEBUG_RECEIVER_CLASS_NAME)
                    .getDeclaredConstructor()
                    .newInstance() as? BroadcastReceiver
            }.getOrNull() ?: return

            registerReceiver(
                receiver,
                IntentFilter(ACTION_DEBUG_INJECT_TAPO_ALERT),
                android.Manifest.permission.DUMP,
                null,
                Context.RECEIVER_EXPORTED
            )
            debugAlertTestReceiver = receiver
        }
    }

    private val activityTracker = object : ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

        override fun onActivityStarted(activity: Activity) {
            if (activity is MonitorActivity) {
                startedMonitorActivities.add(activity)
            }
        }

        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) {
            if (activity is MonitorActivity && !activity.isChangingConfigurations) {
                startedMonitorActivities.remove(activity)
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            if (activity is MonitorActivity) {
                startedMonitorActivities.remove(activity)
            }
        }
    }

    companion object {
        private const val DEBUG_RECEIVER_CLASS_NAME = "com.babycam.service.DebugAlertTestReceiver"
        private const val ACTION_DEBUG_INJECT_TAPO_ALERT = "com.babycam.debug.INJECT_TAPO_ALERT"
    }
}

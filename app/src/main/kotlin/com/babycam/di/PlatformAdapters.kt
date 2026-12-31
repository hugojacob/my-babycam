/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.di

import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Xml
import androidx.core.app.NotificationManagerCompat
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.MonotonicClock
import com.babycam.core.onvif.MulticastGuard
import com.babycam.core.onvif.PullParserProvider
import com.babycam.core.onvif.WifiNetworkBinding
import java.net.Inet4Address
import java.net.NetworkInterface
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

class AndroidClockProvider : ClockProvider {
    override fun now(): Instant = Instant.now()
    override fun zoneId(): ZoneId = ZoneId.systemDefault()
}

class AndroidMonotonicClock : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}

class AndroidXmlPullParserProvider : PullParserProvider {
    override fun newPullParser(): XmlPullParser = Xml.newPullParser()
}

class AndroidMulticastGuard(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : MulticastGuard {

    private val appContext = context.applicationContext

    override suspend fun <T> withMulticastLock(
        tag: String,
        block: suspend (WifiNetworkBinding?) -> T
    ): T {
        val wifiManager = appContext.getSystemService(WifiManager::class.java)
        var lock: WifiManager.MulticastLock? = null
        val binding = withContext(ioDispatcher) {
            lock = wifiManager?.createMulticastLock(tag)?.apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }
            resolveActiveWifiBinding()
        }
        return try {
            block(binding)
        } finally {
            val acquiredLock = lock
            if (acquiredLock != null) {
                withContext(NonCancellable + ioDispatcher) {
                    runCatching {
                        if (acquiredLock.isHeld) {
                            acquiredLock.release()
                        }
                    }
                }
            }
        }
    }

    private fun resolveActiveWifiBinding(): WifiNetworkBinding? {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return null
        val wifiNetwork = findActiveWifiNetwork(cm) ?: return null
        val linkProperties = cm.getLinkProperties(wifiNetwork) ?: return null
        val ifaceName = linkProperties.interfaceName ?: return null
        val networkInterface = runCatching { NetworkInterface.getByName(ifaceName) }.getOrNull()
            ?: return null
        val ipv4 = linkProperties.linkAddresses
            .asSequence()
            .map { it.address }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }
            ?: return null

        return WifiNetworkBinding(
            networkInterface = networkInterface,
            localIpv4Address = ipv4,
            socketBinder = { socket ->
                runCatching { wifiNetwork.bindSocket(socket) }
            }
        )
    }

    private fun findActiveWifiNetwork(cm: ConnectivityManager): Network? {
        val active = cm.activeNetwork
        if (active != null &&
            cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        ) {
            return active
        }
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }
}

class AndroidCriticalSetupChecker(context: Context) {
    private val appContext = context.applicationContext
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)

    fun hasMissingCriticalSetup(): Boolean {
        val stayAwakeOff = runCatching {
            Settings.Global.getInt(
                appContext.contentResolver,
                Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
                0
            ) == 0
        }.getOrDefault(true)
        if (!stayAwakeOff) return true

        val listenerOk = runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(appContext)
                .contains(appContext.packageName)
        }.getOrDefault(false)
        if (!listenerOk) return true

        val overlayOk = runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)
        if (!overlayOk) return true

        val notificationsOk = runCatching {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }.getOrDefault(false)
        if (!notificationsOk) return true

        val fsiOk = runCatching {
            notificationManager?.canUseFullScreenIntent() == true
        }.getOrDefault(false)
        if (!fsiOk) return true

        val batteryOk = runCatching {
            powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) == true
        }.getOrDefault(false)
        return !batteryOk
    }
}

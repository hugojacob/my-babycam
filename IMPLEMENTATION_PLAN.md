# BabyCam Android — Architecture & Implementation Plan

> **Document Status**: Implementation-Ready Architectural & Engineering Plan — **Rev 2 (Hardened via Dual Independent XHigh Reviews)** (No Source Code Generated)  
> **Target Deliverable**: `/Users/hugodj/work/babycam/IMPLEMENTATION_PLAN.md`  
> **Target Platform**: **Google Pixel 3 (`blueline`)** running Android 15+ (`minSdk = 35`, `targetSdk = 35`, LineageOS 22.1+, Snapdragon 845, 4 GB RAM, 5.5" 18:9 OLED `393×786 dp`, no lockscreen PIN/pattern, dedicated device continuously on wired charger)  
> **Network & Distribution**: 100% local home Wi-Fi LAN, zero backend servers, zero cloud/telemetry, private sideloaded APK (not for app store publication)

---

## Table of Contents

1. [Architectural Invariants & Hard Exclusions](#0-architectural-invariants--hard-exclusions)
2. [Section 1 — System Architecture, Module Boundaries, Platform Lifecycle, Persistence & Native-Code Evaluation (R1)](#1-section-1--system-architecture-module-boundaries-platform-lifecycle-persistence--native-code-evaluation-r1)
   - [1.1 System Component Topology](#11-system-component-topology)
   - [1.2 Acyclic Multi-Module Gradle Layout & Domain Interfaces](#12-acyclic-multi-module-gradle-layout--domain-interfaces)
   - [1.3 Threading, Coroutine & Dispatcher Model](#13-threading-coroutine--dispatcher-model)
   - [1.4 Android 15+ (LineageOS 22.1+) Permissions, FGS, BAL, Edge-to-Edge & Power Model](#14-android-15-lineageos-221-permissions-fgs-bal-edge-to-edge--power-model)
   - [1.5 Persistence, Keystore AES-GCM Encryption & DataStore Schemas](#15-persistence-keystore-aes-gcm-encryption--datastore-schemas)
   - [1.6 Kotlin + Media3/ExoPlayer vs. Native C/C++ (NDK/JNI) Engineering Evaluation](#16-kotlin--media3exoplayer-vs-native-cc-ndkjni-engineering-evaluation)
     - [1.6.1 ONVIF Protocol Layer: Custom Kotlin vs. C++ (NDK) vs. 3rd-Party Libraries](#161-onvif-protocol-layer-custom-kotlin-vs-c-ndk-vs-3rd-party-libraries)
3. [Section 2 — Multi-Camera ONVIF & RTSP Streaming Architecture (R2)](#2-section-2--multi-camera-onvif--rtsp-streaming-architecture-r2)
   - [2.1 Multi-Camera Capacity (>2 Cameras) & Hardware Decoder Fallback](#21-multi-camera-capacity-2-cameras--hardware-decoder-fallback)
   - [2.2 ONVIF WS-Discovery & Manual Fallback](#22-onvif-ws-discovery--manual-fallback)
   - [2.3 ONVIF Clock-Skew Compensation, Auth, Media Profiles & Stream URIs](#23-onvif-clock-skew-compensation-auth-media-profiles--stream-uris)
   - [2.4 ONVIF PTZ Control (Pan/Tilt Only)](#24-onvif-ptz-control-pantilt-only)
   - [2.5 Split-Screen, Full-Screen, Orientation, RTSP Transport & Rendering](#25-split-screen-full-screen-orientation-rtsp-transport--rendering)
4. [Section 3 — Alert Triggers, Scheduling & Notification Matching Architecture (R3)](#3-section-3--alert-triggers-scheduling--notification-matching-architecture-r3)
   - [3.1 Non-Intrusive Tapo Notification Monitoring](#31-non-intrusive-tapo-notification-monitoring)
   - [3.2 ONVIF Motion Events (`PullPoint` Subscription)](#32-onvif-motion-events-pullpoint-subscription)
   - [3.3 Scheduling Engine (Start-Day Anchored Overnight Windows)](#33-scheduling-engine-start-day-anchored-overnight-windows)
5. [Section 4 — Wake-Up, Multi-Camera Alert, OS-Managed Screen Timeout & Audio Architecture (R4)](#4-section-4--wake-up-multi-camera-alert-os-managed-screen-timeout--audio-architecture-r4)
   - [4.1 WakeAlertStateMachine Diagram & Transition Table](#41-wakealertstatemachine-diagram--transition-table)
   - [4.2 Wake-Up, Bring-to-Front, Manual Viewing & Settings Guard](#42-wake-up-bring-to-front-manual-viewing--settings-guard)
   - [4.3 Alerts While Already Awake (Same-Camera & Multi-Camera)](#43-alerts-while-already-awake-same-camera--multi-camera)
   - [4.4 Android-Managed Screen Sleep & Activity Teardown](#44-android-managed-screen-sleep--activity-teardown)
   - [4.5 Audio Architecture & Zero Background Audio Invariant](#45-audio-architecture--zero-background-audio-invariant)
6. [Section 5 — Reliability, Utilities, Phased Roadmap & Verification Plan (R5)](#5-section-5--reliability-utilities-phased-roadmap--verification-plan-r5)
   - [5.1 Boot Auto-Start & Service Resilience](#51-boot-auto-start--service-resilience)
   - [5.2 In-App Recent Alert & Notification Log](#52-in-app-recent-alert--notification-log)
   - [5.3 JSON Config Export / Import (`schemaVersion = 1`)](#53-json-config-export--import-schemaversion--1)
   - [5.4 Manual Snapshot & Non-Disruptive Packet-Teed MP4 Recording](#54-manual-snapshot--non-disruptive-packet-teed-mp4-recording)
   - [5.5 Phased Implementation Roadmap](#55-phased-implementation-roadmap)
   - [5.6 Verification, Simulation & Device Test Strategy](#56-verification-simulation--device-test-strategy)
7. [Section 6 — Interactive UI Mockups & Screen Specifications (Mark 1 → Mark 3)](#6-section-6--interactive-ui-mockups--screen-specifications-mark-1--mark-3)
   - [6.1 Iteration Registry](#61-iteration-registry)
   - [6.2 Activity & Screen Catalog (8 Screens)](#62-activity--screen-catalog-8-screens)
   - [6.3 Screen Navigation Map](#63-screen-navigation-map)
   - [6.4 Review & Iteration Checklist](#64-review--iteration-checklist)

---

## 0. Architectural Invariants & Hard Exclusions

BabyCam is a **100% local**, **Kotlin + Jetpack Compose + Material 3** baby monitor application designed for a dedicated phone kept continuously on a charger running **Android 15+ (`minSdk = 35`, `targetSdk = 35`, LineageOS 22.1+)** with **no lockscreen PIN/pattern/password** (`KeyguardManager.isDeviceSecure == false`).

### Hard Exclusions (Non-Negotiable Prohibitions)

| # | Prohibited Capability / Behavior | Enforcement Mechanism in Architecture |
|---|---|---|
| **E1** | **No backend, cloud relay, or telemetry** | Zero internet endpoints; runtime `LocalSubnetValidator` enforces RFC 1918 / link-local IPv4 targets across ONVIF `XAddrs`, `SubscriptionReference`, RTSP URIs, and JSON imports (disabling non-LAN HTTP redirects); manifest sets `android:allowBackup="false"`, `android:fullBackupContent="false"`, and `android:dataExtractionRules` to block Google Drive cloud backup of Room/DataStore; zero crashlytics/analytics SDKs. |
| **E2** | **No PTZ presets or patrolling** | `OnvifMediaPtzClient` exposes only `getPtzConfigurationOptions()`, `continuousMove(pan, tilt)`, and `stop(panTilt = true, zoom = false)`; `GotoPreset`, `SetPreset`, `RemovePreset`, `GetPresets`, `GotoHomePosition`, `SetHomePosition`, `GetPresetTours`, and `OperatePresetTour` are omitted from client & UI. |
| **E3** | **No temporary snooze or force-active schedule overrides** | `CameraEntity.enabled` and `CameraScheduleEntity.enabled` booleans are the sole enable/disable controls. Zero snooze timers or override flags exist in domain/DB/UI (`isAllDay` on a schedule is purely a static 24h window, not an override). |
| **E4** | **No modifying, dismissing, or cancelling Tapo's status-bar notification** | `TapoNotificationListenerService` reads `StatusBarNotification` read-only. Calling `cancelNotification()`, `cancelAllNotifications()`, `snoozeNotification()`, `clearNotificationEffects()`, or `setNotificationPolicy()` is strictly forbidden. |
| **E5** | **No Device Admin (`BIND_DEVICE_ADMIN`), Accessibility, or custom sleep timers** | Android natively manages screen sleep via its system Display Screen Timeout (`MonitorActivity` never holds `FLAG_KEEP_SCREEN_ON`, has no app-side wake countdown, and has no Keep Awake / Sleep Now controls). When Android turns the display off on idle, BabyCam tears down all streams/audio and calls `finishAndRemoveTask()`. |
| **E6** | **No modifying system screen brightness or system media/alarm volume** | `Settings.System.SCREEN_BRIGHTNESS`, `WindowManager.LayoutParams.screenBrightness`, and `AudioManager.setStreamVolume()` are never called. Audio muting/unmuting uses per-player track selection / volume (`0.0f` / `1.0f`). |
| **E7** | **No extra alert sound or chime on wake-up** | Full-screen wake notification uses a silent `IMPORTANCE_HIGH` channel (`setSound(null, null)`, `enableVibration(false)`, `enableLights(false)`). Only the camera's live RTSP audio plays once unmuted. |
| **E8** | **Zero background audio when the screen is off** | Defense-in-depth (`DisplayListener` on `Display.DEFAULT_DISPLAY`, `ACTION_SCREEN_OFF`, `MonitorActivity.onStop`, and a 3 s wake watchdog) tears down all `StreamPlayer` instances and audio sinks whenever the display turns off or UI leaves foreground. |
| **E9** | **No `FOREGROUND_SERVICE_MEDIA_PLAYBACK` on `BabyCamMonitorService`** | Because zero media plays while monitoring with the screen off (and Android 15 restricts `mediaPlayback` FGS from `BOOT_COMPLETED`), the service declares `specialUse` only. |

### Core System Invariants

1. **Process-Resilient Single Source of Truth (`@Singleton AlertCoordinator`)**: `AlertCoordinator` (holding `WakeAlertStateMachine`, `ScheduleEvaluator`, `TapoNotificationMatcher`, `WakeLauncher`, and `AlertLogRepository`) lives in an application-scoped `@Singleton` (`ApplicationScope`) backed by a serialized `Channel<AlertTriggerEvent>(Channel.UNLIMITED)`—NOT tied to `BabyCamMonitorService`'s lifecycle. If an LMK kill or reboot binds `TapoNotificationListenerService` before `BabyCamMonitorService` starts (and Android 15 forbids background FGS starts from NLS), Tapo cry alerts are still evaluated and still wake `MonitorActivity`, which then safely starts `BabyCamMonitorService` from foreground to restore ONVIF `PullPoint` supervisors. `MonitorActivity` observes `StateFlow<MonitorUiState>` and dispatches user intents; it never duplicates alert/timer state.
2. **Credential Confidentiality**: Camera ONVIF/RTSP passwords live in a dedicated `camera_credentials` Room table encrypted at rest via Android Keystore (`AES/GCM/NoPadding`, `AAD = cameraId`) and are masked (`***`) in every log sink, OkHttp/Media3 exception message, crash dump, and default JSON export.
3. **Deterministic Wake/Sleep Lifecycle**: `MonitorActivity` is `singleTask` with `android:showWhenLocked="true"` and `android:turnScreenOn="true"` declared in the manifest (plus programmatic calls in `onCreate()`), tracked by a monotonic `activitySessionId`, and always exits via `finishAndRemoveTask()` on sleep so the next alert wake launches cleanly without stale `onStop()` races.
4. **Pure-JVM Core Logic & Monotonic Timing**: Schedule evaluation, ONVIF XML/digest parsing, Tapo notification text normalization/matching, and `WakeAlertStateMachine` contain zero Android framework dependencies. Wall clock (`ClockProvider`) is used **only** for `ScheduleEvaluator` and `AlertLogEntity` timestamps; `MonotonicClock` (`SystemClock.elapsedRealtime()`) drives debounces, audio-priority dwell, PTZ watchdogs, and PullPoint leases so NTP jumps and DST shifts never break timing.

---

## 1. Section 1 — System Architecture, Module Boundaries, Platform Lifecycle, Persistence & Native-Code Evaluation (R1)

### 1.1 System Component Topology

```text
+---------------------------------------------------------------------------------------------------+
|                                        Android OS / System Services                                |
| [BOOT_COMPLETED / MY_PACKAGE_REPLACED]  [NotificationManager / SBN]  [DisplayManager / Wi-Fi Net] |
+---------+--------------------------------------------+--------------------------------+-----------+
          |                                            |                                |
          v                                            v                                v
+--------------------+                   +-------------------------------+   +----------------------+
| BootAndUpdate-     |                   | TapoNotificationListener-     |   | MonitorActivity      |
| Receiver           |                   | Service (OS-bound, READ-ONLY) |   | (Compose, singleTask)|
| startForeground-   |                   +--------------+----------------+   | - Split/Full View    |
| Service() <5s      |                                  | RawNotification    | - PTZ D-Pad/Joystick |
+---------+----------+                                  v                    | - OS Screen Timeout  |
          |                              +-------------------------------+   | - Alert Log & Picker |
          |                              | @Singleton AlertCoordinator   |   | - Setup/Settings/Bak |
          |                              | (ApplicationScope; survives   |<->+----------+-----------+
          |                              |  FGS death; Channel-backed)   |              | observes
          |                              | - WakeAlertStateMachine       |              | StateFlow
          |                              | - ScheduleEvaluator           |              v
          |                              | - TapoNotificationMatcher     |   +----------------------+
          |                              | - WakeLauncher & AlertLogRepo |   | Media & Capture      |
          v                              +--------------+----------------+   | - RtspStreamManager  |
+--------------------+                                  ^                    |   (Media3 >= 1.5.1)  |
| BabyCamMonitor-    |   ONVIF_MOTION / DisplayOff      |                    | - AudioFocusCtrl     |
| Service (FGS       |----------------------------------+                    | - MediaCaptureMgr    |
|  specialUse)       |                                                       |   (Bitmap / FragMP4) |
| - WifiLock         |-------+                                               +----------+-----------+
| - NetworkCallback  |       |                                                          ^
| - DisplayMonitor   |       v                                                          | RTSP / TCP
| - PullPoint Supv.  |   +--------------------+         +---------------+               |
+--------------------+   | OnvifEvent-        |         | Repositories  |               v
                         | Subscriber         |         | & Security    |    +----------------------+
                         | (PullPoint loops)  |         | - Room DB +   |    | Local Wi-Fi Cameras  |
                         +---------+----------+         |   Credentials |    | (Tapo / Generic ONVIF|
                                   |                    | - Keystore    |    +----------------------+
                                   v                    | - DataStore   |
                         +--------------------+         | - JSON Backup |
                         | OnvifDiscovery &   |         +---------------+
                         | OnvifMediaPtzClient|<--- SOAP / HTTP / UDP 3702 -->
                         +--------------------+
```

#### Component Responsibilities

| Component | Process / Lifecycle | Primary Responsibilities |
|---|---|---|
| **`AlertCoordinator`** | `@Singleton` (`ApplicationScope`) | Process-scoped single source of truth; consumes serialized `Channel<AlertTriggerEvent>(Channel.UNLIMITED)` from both `TapoNotificationListenerService` and `OnvifEventSubscriber`; runs `TapoNotificationMatcher`, `ScheduleEvaluator`, and `WakeAlertStateMachine`; drives BAL `WakeLauncher` (and `ON_AFTER_RELEASE` user-activity refresh on repeat alerts) and `AlertLogRepository` writes. Survives FGS process-start ordering races. |
| **`BabyCamMonitorService`** | Long-lived `Service` (`START_STICKY`, FGS `specialUse`) | Maintains `WifiLock`, registers `ConnectivityManager.NetworkCallback` (`TRANSPORT_WIFI`) for instant backoff reset on Wi-Fi regain, supervises per-camera `OnvifEventSubscriber` jobs, monitors `DisplayManager.DisplayListener` (`Display.DEFAULT_DISPLAY`) & `ACTION_SCREEN_OFF`, and hosts `MediaCaptureManager.stopRecording()` `NonCancellable` finalization. |
| **`TapoNotificationListenerService`** | OS-bound `NotificationListenerService` | Listens for posted/updated notifications matching configured Tapo package (`com.tplink.iot`); skips group summaries (unless debug-logging enabled), ongoing notifications, and stale pre-rebind notifications; tracks per-`sbn.key` seen lines to prevent InboxStyle appended-line re-triggers; feeds `AlertCoordinator` directly without ever mutating/cancelling notifications. |
| **`BootAndUpdateReceiver`** | Manifest `BroadcastReceiver` (`exported="true"` for system actions) | Receives `ACTION_BOOT_COMPLETED`, `QUICKBOOT_POWERON`, and `ACTION_MY_PACKAGE_REPLACED` (so sideloaded APK updates immediately restore monitoring); performs zero blocking I/O in `onReceive()` and calls `startForegroundService()` wrapped in `try/catch (ForegroundServiceStartNotAllowedException)`. |
| **`MonitorActivity`** | `singleTask` Compose `ComponentActivity` (`exported="true"`) | Declares `android:showWhenLocked="true"`, `android:turnScreenOn="true"`, and `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden"` in Manifest; assigns a monotonic `activitySessionId` to prevent stale `onStop()` races; calls `startForegroundService(BabyCamMonitorService)` from foreground `onStart()` if monitoring is enabled; calls `requestDismissKeyguard()` on unlocked swipe keyguards; invokes `finishAndRemoveTask()` on sleep. |
| **`OnvifDiscoveryClient`** | Stateless helper (`:core:onvif`) | Acquires `WifiManager.MulticastLock`, binds `MulticastSocket` to active `TRANSPORT_WIFI` IPv4 interface on ephemeral port `0` (`>= 16 KB` receive buffer), sends typed + untyped WS-Discovery SOAP 1.2 `Probe`s to `239.255.255.250:3702`, validates LAN-only `XAddrs` via `LocalSubnetValidator`, deduplicates devices, and releases `MulticastLock` in `finally`. |
| **`OnvifMediaPtzClient`** | Stateless HTTP/SOAP client (`:core:onvif`) | Executes `GetSystemDateAndTime` (with `LocalDateTime` fallback and auto-resync on `401`/`FailedAuthentication`), WS-Security `UsernameToken` + custom RFC 2617/7616 HTTP Digest auth, `GetCapabilities`/`GetServices` (`trt`/`tr2`), `GetProfiles`, `GetStreamUri`, `GetConfigurationOptions`, and serialized pan/tilt-only PTZ `ContinuousMove` + preemptive `Call.cancel()` + 3× retried `Stop`. |
| **`OnvifEventSubscriber`** | Per-camera coroutine supervisor | Runs `CreatePullPointSubscription` (`PT2M` lease) -> `PullMessages` loop (with `1_000 ms` early-EOF floor and `PropertyOperation="Initialized"` seeding) -> lease-safe `Renew` -> best-effort `Unsubscribe`, anchored to `MonotonicClock`, with per-camera health state surfaced in UI. |
| **`RtspStreamManager`** | `@Singleton` foreground-controlled manager (`:core:streaming`) | Owns `1..N` `StreamPlayer` instances (Media3 `>= 1.5.1` primary behind `StreamPlayer` abstraction on `Dispatchers.Main.immediate`); enforces RTP-over-TCP, `handleAudioFocus = false`, serialized `TEARDOWN`-before-`SETUP` on `SD <-> HD` switch (Tapo 2-session limit), tier lock while recording, frozen-frame staleness watchdog (`> 5 s`), `setEnableDecoderFallback(true)` + software fallback, and ordered teardown on screen-off/settings/sleep. |
| **`AudioFocusController`** | Stateless execution adapter (`:core:streaming`) | Applies `WakeAlertStateMachine`'s `activeAudioCameraId` and `isMuted` truth onto `RtspStreamManager` players—disabling audio track selection (`TRACK_TYPE_AUDIO`) on non-focused/non-recording tiles so at most **1 `AudioTrack`** opens—without altering OS volume. |
| **`ScheduleEvaluator`, `TapoNotificationMatcher`, `WakeAlertStateMachine`** | Pure-JVM domain engines (`:core:alerts`) | Zero Android framework dependencies; start-day anchored overnight + `isAllDay` schedule evaluation, multi-camera collision-safe Tapo matching, and monotonic-clock wake/alert/audio/settings-guard reducer. |
| **`AlertLogRepository`** | Room-backed DAO wrapper (`:core:data`) | Persists bounded alert & notification history (max 500 entries / configurable 30-day retention, throttled pruning every 25 inserts, raw fields capped at 512 chars / 10 lines) + 1-tap text picker and **Clear Alert Log** action. |
| **`ConfigBackupManager`** | SAF + Kotlinx Serialization (`:core:data`) | Exports/imports `schemaVersion = 1` JSON backups (`<= 2 MB` SAF limit, `REDACTED` default or `PBKDF2WithHmacSHA256` `310_000` iter + `AES-GCM` with AAD) via atomic Room transactions and `(host, onvifPort)` collision checks. |
| **`MediaCaptureManager`** | `@Singleton` capture controller (`:core:streaming`) | Captures native-resolution frame snapshots (`TextureView.getBitmap(videoW, videoH)` / `PixelCopy`) to `Pictures/BabyCam` and tees compressed RTSP samples off `InternalPlaybackThread` via a bounded `Channel` into **`androidx.media3:media3-muxer` `FragmentedMp4Muxer`** (`Movies/BabyCam`, `ParcelFileDescriptor`, startup orphan `IS_PENDING = 1` sweep). |

---

### 1.2 Acyclic Multi-Module Gradle Layout & Domain Interfaces

#### Module Dependency Graph (Strictly Acyclic — 6 Modules)

```text
                    +----------+
                    |   :app   |  (UI, Services, Receivers, DI wiring, Manifest)
                    +----+-----+
         +---------------+---------------+---------------+
         |               |               |               |
         v               v               v               v
  +------------+  +------------+  +------------+  +-------------+
  | :core:data |  | :core:onvif|  | :core:     |  | :core:      |
  | (Room,     |  | (SOAP, WSD,|  |  streaming |  |  alerts     |
  |  Keystore, |  |  Digest,   |  | (Media3,   |  | (Scheduler, |
  |  DataStore,|  |  PullPoint)|  |  FragMP4,  |  |  FSM,       |
  |  Backup)   |  +-----+------+  |  Audio)    |  |  TapoMatch) |
  +------+-----+        |         +-----+------+  +------+------+
         |              |               |                |
         +--------------+---------------+----------------+
                                        |
                                        v
                                 +-------------+
                                 | :core:model |  (Pure Kotlin domain models & interfaces)
                                 +-------------+
```

> **Simplification Note**: `ScheduleEvaluator` (~60 lines) is folded into `:core:alerts` alongside `TapoNotificationMatcher` and `WakeAlertStateMachine` to reduce Gradle module configuration overhead while keeping the entire domain core 100% pure-JVM.

#### Module Boundaries & Testability Rules

| Module | Dependencies | Android Framework Allowed? | Primary Test Target |
|---|---|---|---|
| **`:core:model`** | Kotlin stdlib, `kotlinx-coroutines-core`, native `java.time` (built into `minSdk = 35`; no desugaring needed) | **No** (Pure JVM) | Pure JVM unit tests |
| **`:core:alerts`** | `:core:model` | **No** (Pure JVM) | JUnit 5 parameterized overnight/DST/all-day schedule tests + Turbine FSM & Tapo matcher tests |
| **`:core:onvif`** | `:core:model`, OkHttp, `compileOnly("org.xmlpull:xmlpull:1.1.3.1")` + `testImplementation("net.sf.kxml:kxml2:2.3.0")` (injected `PullParserProvider` backed by `android.util.Xml.newPullParser()` in `:app`—never `implementation(kxml2)`, which causes AGP `Duplicate class org.xmlpull.v1.XmlPullParser` against `android.jar`) | Minimal (`MulticastLock` wrapped behind `MulticastGuard` interface; `PullParserProvider` supplied by `:app`) | JUnit 5 + MockWebServer + mock UDP socket tests |
| **`:core:data`** | `:core:model`, Room, DataStore, `kotlinx-serialization-json` | Yes (Room, Keystore, SAF `ContentResolver`) | Robolectric + in-memory Room + Android Keystore tests |
| **`:core:streaming`** | `:core:model`, Media3 `>= 1.5.1` (`exoplayer`, `exoplayer-rtsp`, `muxer`) | Yes (`MediaCodec`, `FragmentedMp4Muxer`, `MediaStore`, `TextureView`/`SurfaceView`) | Robolectric + Tapo-quirk scripted mock RTSP + `MediaMTX` integration tests |
| **`:app`** | All `:core:*` modules, Compose BOM, **Material 3 (`androidx.compose.material3`, `material-icons-extended`)**, Hilt/manual DI, Lifecycle | Yes (Activity, Services, BroadcastReceiver, Notification APIs) | Compose UI tests + `android preview render` + `connectedDebugAndroidTest` on API 35+ |

#### Core Domain Models & Interfaces (`:core:model`)

```kotlin
package com.babycam.core.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

enum class TriggerType {
    TAPO_BABY_CRY,
    ONVIF_MOTION
}

enum class StreamQualityMode {
    AUTO,       // SD in split-screen, HD in full-screen
    FORCED_HD,
    FORCED_SD
}

enum class ResolvedStreamTier {
    HD_MAIN,
    SD_SUB
}

data class CameraConfig(
    val id: String,
    val displayName: String,
    val enabled: Boolean,
    val host: String,
    val onvifPort: Int = 2020, // Tapo default; generic ONVIF commonly 80 or 8000
    val username: String,
    val hasStoredPassword: Boolean,
    val requiresPasswordReentry: Boolean = false,
    val clockOffsetMs: Long = 0L,
    val mainStreamUri: String,
    val subStreamUri: String,
    val mainProfileToken: String? = null,
    val subProfileToken: String? = null,
    val ptzSupported: Boolean = false,
    val ptzProfileToken: String? = null,
    val ptzTimeoutSupported: Boolean = true,
    val ptzPanMin: Float = -1f,
    val ptzPanMax: Float = 1f,
    val ptzTiltMin: Float = -1f,
    val ptzTiltMax: Float = 1f,
    val onvifMotionSupported: Boolean = false,
    val tapoCameraName: String = displayName,
    val tapoAliases: List<String> = emptyList(),
    val tapoKeywords: List<String> = DEFAULT_TAPO_CRY_KEYWORDS,
    val tapoNegativeKeywords: List<String> = DEFAULT_TAPO_NEGATIVE_KEYWORDS,
    val sortOrder: Int = 0
) {
    companion object {
        val DEFAULT_TAPO_CRY_KEYWORDS = listOf("baby crying", "cry detected")
        val DEFAULT_TAPO_NEGATIVE_KEYWORDS = listOf("not crying", "stopped crying", "crying detection")
    }
}

data class CameraSchedule(
    val id: String,
    val cameraId: String,
    val name: String,
    val enabled: Boolean,
    val activeDays: Set<DayOfWeek>, // Anchored to the START day of the window
    val startTime: LocalTime,
    val endTime: LocalTime,
    val isAllDay: Boolean = false,  // Static 24h window for activeDays (not an override)
    val triggers: Set<TriggerType>
) {
    fun isStructurallyValid(): Boolean =
        activeDays.isNotEmpty() && triggers.isNotEmpty() && (isAllDay || startTime != endTime)
}

data class AlertTriggerEvent(
    val eventId: String,
    val cameraId: String,
    val triggerType: TriggerType,
    val timestamp: Instant,
    val summary: String,
    val rawNotification: RawTapoNotification? = null
)

data class RawTapoNotification(
    val key: String,
    val packageName: String,
    val postTimeMs: Long,
    val title: String?,
    val text: String?,
    val bigText: String?,
    val subText: String?,
    val textLines: List<String>
)

enum class AlertOutcome {
    WOKE_SCREEN,
    REFRESHED_WAKE_FULLSCREEN,
    REFRESHED_WAKE_SPLIT,
    SWITCHED_MULTI_CAMERA_SPLIT,
    MANUAL_MODE_ALERT_FOCUS,
    SUPPRESSED_SETTINGS_GUARD,
    SUPPRESSED_SCHEDULE_INACTIVE,
    SUPPRESSED_CAMERA_DISABLED,
    SUPPRESSED_DEBOUNCE,
    UNMATCHED_TAPO_NOTIFICATION
}

data class AlertLogEntry(
    val id: Long = 0L,
    val timestampMs: Long,
    val triggerType: TriggerType,
    val cameraId: String?,
    val cameraNameSnapshot: String?,
    val scheduleId: String?,
    val outcome: AlertOutcome,
    val reasonDetail: String,
    val rawTitle: String?,
    val rawText: String?,
    val rawBigText: String?,
    val rawSubText: String?,
    val rawTextLinesJson: String? // JSON array of capped strings (max 10 lines x 512 chars)
)

interface ClockProvider {
    fun now(): Instant
    fun zoneId(): ZoneId
}

interface MonotonicClock {
    fun elapsedRealtimeMs(): Long // Used for debounces, audio-priority dwell, PTZ & PullPoint leases
}

sealed interface CredentialReadResult {
    data class Found(val plainPassword: String) : CredentialReadResult
    data object Missing : CredentialReadResult
    data class Corrupted(val cause: Throwable) : CredentialReadResult
}

interface CredentialVault {
    suspend fun savePassword(cameraId: String, plainPassword: String)
    suspend fun readPassword(cameraId: String): CredentialReadResult
    suspend fun deletePassword(cameraId: String)
}
```

#### Cross-Module Engine Interfaces

```kotlin
package com.babycam.core.streaming

import com.babycam.core.model.ResolvedStreamTier
import kotlinx.coroutines.flow.StateFlow

enum class PlayerPlaybackState {
    IDLE, CONNECTING, BUFFERING, PLAYING, STALLED, RECOVERING, ERROR, STOPPED
}

data class PlayerDiagnostics(
    val cameraId: String,
    val activeTier: ResolvedStreamTier,
    val state: PlayerPlaybackState,
    val usingSoftwareFallback: Boolean = false,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val isMuted: Boolean = true,
    val isRecording: Boolean = false,
    val isWaitingForKeyframe: Boolean = false,
    val lastRenderedFrameElapsedMs: Long = 0L,
    val lastError: String? = null
)

/** Abstraction over a Scoped Storage MediaStore ParcelFileDescriptor / FileChannel sink. */
interface RecordingSink : AutoCloseable {
    val displayName: String
    fun openFileDescriptor(): Any // android.os.ParcelFileDescriptor on Android; mock in JVM tests
    suspend fun markComplete()
    suspend fun abortAndDelete()
}

interface StreamPlayer {
    val diagnostics: StateFlow<PlayerDiagnostics>
    fun attachSurface(surfaceHandle: Any) // TextureView or SurfaceView wrapper
    fun detachSurface()
    fun play(uri: String, tier: ResolvedStreamTier, audioEnabled: Boolean, muted: Boolean)
    fun setAudioMode(audioEnabled: Boolean, muted: Boolean)
    fun startRecording(sink: RecordingSink): Result<Unit>
    suspend fun stopRecording(): Result<String?>
    fun stopAndRelease()
}

interface StreamPlayerFactory {
    fun create(cameraId: String): StreamPlayer
}
```

---

### 1.3 Threading, Coroutine & Dispatcher Model

| Scope / Owner | Dispatcher | Lifecycle & Cancellation Rules |
|---|---|---|
| **`ApplicationScope`** (`@Singleton AlertCoordinator`) | `SupervisorJob() + Dispatchers.Default` | Process-scoped; survives `BabyCamMonitorService` restarts and LMK rebinds. Drains serialized `Channel<AlertTriggerEvent>(Channel.UNLIMITED)` through `WakeAlertStateMachine`, BAL `WakeLauncher`, and `AlertLogRepository` writes. |
| **`ServiceScope`** (`BabyCamMonitorService`) | `SupervisorJob() + Dispatchers.Default` | Created in `onCreate()`, cancelled in `onDestroy()`. Hosts `ConnectivityManager.NetworkCallback`, `DisplayMonitor`, per-camera `PullPointScope`s, and `MediaCaptureManager.stopRecording()` finalization (`withContext(NonCancellable)` bounded to `1_500 ms` so `finishAndRemoveTask()` never truncates MP4 muxing). |
| **Per-Camera `PullPointScope`** | Child of `ServiceScope`, HTTP/SOAP on `Dispatchers.IO` | One child `Job` per camera where `camera.enabled && !camera.requiresPasswordReentry && anyEnabledScheduleHasOnvifMotion`. Reconciled whenever camera/schedule DB flows emit. Cancelled with best-effort `withTimeoutOrNull(1_500L) { unsubscribe() }` **outside** the reconnect mutex so hanging cameras never stall Wi-Fi flap recovery. |
| **`MonitorViewModelScope`** | `viewModelScope` (`Dispatchers.Main.immediate`) | Drives Compose UI state and binds surface views to `@Singleton RtspStreamManager` only while `isActivityStarted && isDisplayOn && state.shouldStream` (config-change rotation and dark-mode `uiMode` toggles are handled in-place without teardown). |
| **ExoPlayer / Media3 Playback (`@Singleton RtspStreamManager`)** | `Dispatchers.Main.immediate` (Media3 application thread) | All `ExoPlayer` API calls (`setMediaItem`, `prepare`, `play`, `trackSelectionParameters`, `volume`, `release`) execute strictly on `Main.immediate`. Packet-teed MP4 muxing and G.711->AAC transcoding run off `InternalPlaybackThread` via a bounded `Channel` on `Dispatchers.IO`. |
| **Discovery & ONVIF SOAP** | `Dispatchers.IO` (sockets/HTTP) + `Dispatchers.Default` (XML parsing/SHA-1) | Bounded timeouts: WS-Discovery probe window `3_500 ms` (`MulticastLock` released in `finally`); SOAP RPC `connect = 3_000 ms`, `read = 5_000 ms`; PTZ RPC `connect = 1_500 ms`, `read = 2_000 ms`; PullPoint long-poll `pullTimeout = clamp(grantedTtl / 3, 2s, 30s)`, `readTimeout = pullTimeout + 10s`. |
| **Backpressure & Serialization** | `Channel<AlertTriggerEvent>(Channel.UNLIMITED)` + single-writer actor/mutex | Trigger events funnel into `AlertCoordinator`'s sequential `Channel` so simultaneous Tapo + ONVIF alerts cannot drop or race state transitions. Per-camera PTZ commands serialize through a single-writer actor tracking `moveEpoch`, cancelling in-flight OkHttp `Call`s before sending 3×-retried `Stop`. |

---

### 1.4 Android 15+ (LineageOS 22.1+) Permissions, FGS, BAL, Edge-to-Edge & Power Model

#### Manifest Permissions & Android 15 Contract (`minSdk = 35`, `targetSdk = 35`)

Because `minSdk = 35` eliminates all legacy API 30–34 compatibility branches, every modern Android 15 API (`canUseFullScreenIntent()`, `setPendingIntentCreatorBackgroundActivityStartMode()`, `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `WIFI_MODE_FULL_LOW_LATENCY`, `dataExtractionRules`, and `ForegroundServiceStartNotAllowedException`) is invoked **unconditionally without `Build.VERSION.SDK_INT` guards**.

| Permission / Declaration | Purpose | Android 15 (`API 35` / LineageOS 22.1+) Behavior |
|---|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Local LAN RTSP/ONVIF sockets & Wi-Fi state checks | Normal (install-time) |
| `CHANGE_WIFI_MULTICAST_STATE` | Acquire `WifiManager.MulticastLock` for WS-Discovery `239.255.255.250:3702` | Normal (install-time) |
| `FOREGROUND_SERVICE` | Run persistent `BabyCamMonitorService` | Normal |
| `FOREGROUND_SERVICE_SPECIAL_USE` + `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="continuous_local_baby_camera_alert_monitoring" />` | Declare FGS type for local ONVIF/Tapo alert monitoring without media playback | **Required**. Avoids Android 15's 6-hour `dataSync` timeout and `BOOT_COMPLETED` ban on `mediaPlayback`/`dataSync` FGS types. **Do NOT** declare `mediaPlayback` on `BabyCamMonitorService`. |
| `WAKE_LOCK` | Transient CPU `PARTIAL_WAKE_LOCK` during alert processing & transient display wake / `ON_AFTER_RELEASE` timeout poke | Normal |
| `RECEIVE_BOOT_COMPLETED` | Start monitoring automatically after reboot (`BootAndUpdateReceiver`, alongside `ACTION_MY_PACKAGE_REPLACED` for sideloaded APK updates) | Both `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` are eligible to start a `specialUse` FGS on Android 15 |
| `USE_FULL_SCREEN_INTENT` | Launch/wake `MonitorActivity` via silent `IMPORTANCE_HIGH` `fullScreenIntent` when screen is off | Always check `notificationManager.canUseFullScreenIntent()`; prompt `Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT` in Setup Checklist if not granted |
| `SYSTEM_ALERT_WINDOW` | Grants BAL exemption so `AlertCoordinator` can bring `MonitorActivity` to front when unlocked/in another app or if DND suppresses `fullScreenIntent` | Special App Access (`ACTION_MANAGE_OVERLAY_PERMISSION`). Grants BAL **Activity** launch (`Settings.canDrawOverlays`), **but on Android 15 does NOT exempt background FGS starts** unless an overlay window is currently visible (hence `AlertCoordinator` lives in `ApplicationScope`, not `BabyCamMonitorService`) |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Prevent Doze from throttling PullPoint long-polls and background wake latency | Guided system dialog (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) |
| `POST_NOTIFICATIONS` | Show persistent monitoring FGS notification & silent wake full-screen intent notification | **Required runtime permission** |
| `BIND_NOTIFICATION_LISTENER_SERVICE` (on `<service>`) | Bind `TapoNotificationListenerService` | User enables in `ACTION_NOTIFICATION_LISTENER_SETTINGS`. On sideloaded APKs on Android 15, requires **App Info -> ⋮ -> Allow restricted settings** first (guided explicitly in Setup Checklist) |
| **Scoped Storage (`MediaStore`)** | Save snapshots (`Pictures/BabyCam`) and MP4 recordings (`Movies/BabyCam`) | Zero storage permission needed for app-created `MediaStore` writes (`IS_PENDING = 1 -> 0`) |

#### Manifest Security, Edge-to-Edge, Backup & Cleartext Configuration (`AndroidManifest.xml` & `network_security_config.xml`)
- **Zero Cloud Backup (E1 Enforcement)**: `<application>` MUST set `android:allowBackup="false"` and `android:dataExtractionRules="@xml/data_extraction_rules"` (excluding all Room DB, credentials, and DataStore files from Google Drive Auto Backup and device-to-device transfer—preventing both E1 cloud leakage and Keystore-unreadable ciphertexts on restored devices).
- **Android 15 Mandatory Edge-to-Edge**: Android 15 enforces edge-to-edge rendering for `targetSdk = 35`. `MonitorActivity` calls `enableEdgeToEdge()` in `onCreate()`, and all Compose screens apply explicit `WindowInsets` (`statusBarsPadding()`, `navigationBarsPadding()`, `displayCutoutPadding()`) so top HUD bars, split-screen tiles, and bottom overlay buttons never collide with gesture bars or camera cutouts in Portrait or Landscape.
- **Explicit `android:exported`**: `MonitorActivity` (`exported="true"`), `BootAndUpdateReceiver` (`exported="true"` for system actions), `TapoNotificationListenerService` (`exported="true"` guarded by `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE`), `BabyCamMonitorService` (`exported="false"`).
- **LAN Cleartext + Runtime Subnet Validation**: Home Wi-Fi IP cameras serve ONVIF SOAP over HTTP (`:2020`, `:80`, `:8000`) and RTSP over TCP (`:554`). The manifest declares `android:networkSecurityConfig="@xml/network_security_config"` with `<base-config cleartextTrafficPermitted="true" />`, paired with a mandatory runtime **`LocalSubnetValidator`** (enforcing RFC 1918 `10/8`, `172.16/12`, `192.168/16`, or link-local IPv4 targets and disabling OkHttp redirects to non-LAN IPs across all ONVIF/RTSP/import paths).

#### Background Activity Launch (BAL) & Screen Wake on Android 15 (No PIN/Pattern)

On Android 15, `Service.startActivity()` from the background is strictly blocked by BAL restrictions whenever the screen is awake and another app is in front, or when `MonitorActivity` is not recently visible. Because the target device has **no PIN/pattern** (`KeyguardManager.isDeviceSecure == false`) and runs **Android 15+ (`minSdk = 35`, LineageOS 22.1+)**:

1. **Manifest-First + `fullScreenIntent`-First Wake (Avoiding `ACQUIRE_CAUSES_WAKEUP` Self-Sabotage)**:
   - **Manifest & Activity Preconditions**: Declare `android:showWhenLocked="true"`, `android:turnScreenOn="true"`, and `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden"` directly on `<activity android:name=".MonitorActivity">` (`ActivityTaskManagerService` checks manifest flags *before* `onCreate()`), **and** also invoke `setShowWhenLocked(true)` / `setTurnScreenOn(true)` in `onCreate()`. If `!keyguardManager.isDeviceSecure && keyguardManager.isKeyguardLocked` (unlocked "Swipe" keyguard), call `keyguardManager.requestDismissKeyguard(this, null)` in `onCreate()` so leaving the stream or opening overlays doesn't hit the swipe screen.
   - **Live Visibility Tracking (`isActivityStartedAndNotFinishing`)**: Track live Activity visibility via `Application.ActivityLifecycleCallbacks` (`onActivityStarted` / `onActivityStopped` guarded by `!activity.isChangingConfigurations` and `isFinishing`) paired with a monotonic `activitySessionId`.
   - **When Display Is OFF (`!powerManager.isInteractive`)**:
     - Acquire ONLY a transient CPU `PARTIAL_WAKE_LOCK` (`timeout = 10_000L`) while evaluating the alert and posting the wake trigger.
     - **CRITICAL — Do NOT acquire `ACQUIRE_CAUSES_WAKEUP` before posting `fullScreenIntent`!** On Android 15, SystemUI (`NotificationInterruptStateProviderImpl`) only auto-launches a `fullScreenIntent` when `!powerManager.isInteractive` (or dreaming / keyguard showing). Turning the display on first on a no-PIN device makes SystemUI see `isInteractive == true && !isKeyguardLocked` and **downgrade the full-screen intent to a silent heads-up notification over the launcher**.
     - Check `NotificationManagerCompat.areNotificationsEnabled(context)` and `notificationManager.canUseFullScreenIntent()`:
       - If both are enabled, post the silent `IMPORTANCE_HIGH` notification (`setSound(null, null)`, `enableVibration(false)`, `enableLights(false)`, `setFullScreenIntent(pendingIntent, true)`, `setCategory(NotificationCompat.CATEGORY_ALARM)`) **while the screen is still OFF**, building the `PendingIntent` with creator-side BAL opt-in directly:
         ```kotlin
         val optionsBundle = ActivityOptions.makeBasic()
             .setPendingIntentCreatorBackgroundActivityStartMode(
                 ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
             ).toBundle()
         ```
         *(Note: `setPendingIntentCreatorBackgroundActivityStartMode` is the creator-side API for `PendingIntent.getActivity(...)`, as distinct from sender-side `setPendingIntentBackgroundActivityStartMode`.)*
       - **Fallback / Watchdog**: If notifications or `fullScreenIntent` are disabled—OR if a **`400–500 ms` launch watchdog** fires while `!isActivityStartedAndNotFinishing` (e.g., Do Not Disturb suppressed the full-screen intent)—acquire the separate **transient display WakeLock** (`@Suppress("DEPRECATION") PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE`, `timeout = 3_000L`) and call `startActivity(wakeIntent)` via `SYSTEM_ALERT_WINDOW` (`Settings.canDrawOverlays(context)`). Similarly, if `MonitorActivity.onCreate()` executes while `!powerManager.isInteractive`, acquire the transient display WakeLock briefly and release it immediately once `display.state == Display.STATE_ON` (`ON_AFTER_RELEASE` hands idle timeout cleanly to Android).
     - Cancel the transient wake notification once **both** `MonitorActivity.onWindowFocusChanged(true)` AND `display.state == Display.STATE_ON` hold—with a **`10 s` safety auto-cancel timer** in case a system shade/overlay delays `onWindowFocusChanged(true)`—and release all transient WakeLocks immediately so Android's system screen timeout governs when the screen turns off.
   - **When Display Is Already ON (`powerManager.isInteractive`)** (e.g., user is on launcher or another app, or `MonitorActivity` is already visible):
     - Poke Android's native idle screen timeout via a brief acquire-and-release (`100 ms`) of `PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE` so a follow-up alert naturally resets Android's display sleep timer without ever setting `FLAG_KEEP_SCREEN_ON`.
     - If `isActivityStartedAndNotFinishing` is `true`, `AlertCoordinator` updates `WakeAlertStateMachine` directly—no Activity relaunch needed.
     - If `!isActivityStartedAndNotFinishing` (another app or launcher is in front), `Settings.canDrawOverlays(context)` grants the `SYSTEM_ALERT_WINDOW` BAL exemption so `startActivity(wakeIntent)` immediately brings `MonitorActivity` (`singleTask`) to the foreground.
2. **WakeLock Separation Rule (Critical Android API Constraint)**:
   - Android's `PowerManager.newWakeLock()` throws `IllegalArgumentException` if `ACQUIRE_CAUSES_WAKEUP` is combined with `PARTIAL_WAKE_LOCK`.
   - Therefore, CPU wake locks (`PARTIAL_WAKE_LOCK`) and fallback display wakeup locks (`SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP | ON_AFTER_RELEASE`) MUST always be acquired as **two separate `PowerManager.WakeLock` objects** with explicit bounded timeouts and `finally` / lifecycle-driven `release()`.

#### Always-On-Charger Power, Wi-Fi & Pixel 3 (`blueline`) Hardware Strategy

- **Auto-Managed CPU `PARTIAL_WAKE_LOCK` (Critical `msm-4.9` & Android 15 `WifiLock` Reality)**:
  - While Android Doze (`DeviceIdleController`) stays inactive while charging (`mCharging == true`), Linux kernel opportunistic suspend (`autosleep` → `suspend-to-RAM`) **still engages on Pixel 3 (`blueline`, `msm-4.9`) when the screen is off on a charger**, AND Android 14/15 `WifiLockManager` automatically deactivates `WIFI_MODE_FULL_LOW_LATENCY` whenever the screen turns off.
  - **Tapo Baby Cry (`TapoNotificationListenerService`)**: Safe **without** a continuous CPU WakeLock (`WCN3990` WoWLAN unicast TCP wake filters wake the AP on incoming FCM pushes; BabyCam uses only a transient `10 s` `PARTIAL_WAKE_LOCK` to wake the UI).
  - **ONVIF Motion (`PullPoint` HTTP long-polls)**: **Requires an active `PARTIAL_WAKE_LOCK`** because `CLOCK_MONOTONIC` freezes during Linux suspend (stalling OkHttp `readTimeout` and Kotlin `delay()` while Tapo's `PT2M` lease silently expires).
  - **Automatic Policy**: `BabyCamMonitorService` **automatically acquires `PARTIAL_WAKE_LOCK` only while ≥1 camera has an active `OnvifEventSubscriber` (`PullPoint`) job** (~150–300 mW idle on Kryo 385 Silver cores) and **releases it completely when monitoring Tapo Cry only**, letting `blueline` suspend ice-cold. A single manual force-on escape hatch (**"Keep phone awake in background"**, default `false`) lives under collapsible **Settings → Advanced** for rare router/WoWLAN wake delays on Cry-only setups.
- **Pixel 3 (`blueline`) Thermal, OLED & 4 GB RAM Discipline**:
  - **Battery Longevity (Anti-Swelling)**: Power via a **cool wired USB-C charger (5V/1A–2A)**—**never** a wireless Qi stand (Pixel Stand), which adds 5–10 °C of inductive heat 24/7. Enable LineageOS 22.1 Charging Control (80% cap) if exposed by the `blueline` health HAL (or ACC / smart-plug cycling).
  - **LG POLED Burn-In Prevention**: Zero `FLAG_KEEP_SCREEN_ON` keeps the OLED off >95% of the night; Setup Checklist also recommends disabling **Always-On Display (Ambient Display)** in Android Display Settings to prevent static clock burn-in and `Display.STATE_DOZE` wake edge cases.
  - **SDM845 Venus VPU vs. 4 GB RAM**: Snapdragon 845's Venus VPU (`concurrent-instances max="16"`, 4K@60 throughput) easily hardware-decodes 6–8 SD streams concurrently; the real bottleneck on Pixel 3 is **4 GB LPDDR4X RAM + Android 15 `lmkd`** shared with Play Services and the heavy Tapo app, making immediate `StreamPlayer` teardown on `IDLE_SCREEN_OFF` and `SETTINGS_GUARD` essential.

#### Guided Setup Checklist UI (Plain-English Labels + `ⓘ` Tooltips)

The in-app Setup Checklist verifies each requirement live in `onResume()` with deep-link action buttons and a tappable `ⓘ` explanation on every row:
1. **Allow screen to sleep while charging** (`Settings.Global.STAY_ON_WHILE_PLUGGED_IN == 0`): Promoted to row #1 (deduplicated, red error styling if ON) with 1-tap jump to Developer Options, paired with the **Screen turn-off timer** card (`Settings.ACTION_DISPLAY_SETTINGS`, plus Always-On Display off tip).
2. **Read Tapo cry notifications**: `NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(packageName)` -> opens `Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS` (with Android 15 sideload tip: **App Info -> ⋮ -> Allow restricted settings**).
3. **Bring live video to the front** (`Settings.canDrawOverlays(ctx)`): Opens `Settings.ACTION_MANAGE_OVERLAY_PERMISSION`.
4. **Wake screen for alerts**: Checks `areNotificationsEnabled(ctx)` and `notificationManager.canUseFullScreenIntent()`.
5. **Unrestricted background running**: Checks `powerManager.isIgnoringBatteryOptimizations(packageName)` (insurance if USB-C disconnects, plus tip to also set the **Tapo app** to Unrestricted battery usage).
6. **Do Not Disturb allows wake-ups**: Inspects `notificationManager.currentInterruptionFilter` and warns if DND is active.
7. **Conditional Camera Password Re-Entry Banner**: Hidden during normal setup; surfaces **only** when `requiresPasswordReentry == true` (e.g., after an OTA or redacted backup import). Plus a subtle, dismissible **Pixel 3 24/7 charger tip** card.

---

### 1.5 Persistence, Keystore AES-GCM Encryption & DataStore Schemas

#### Room Database Schema (`BabyCamDatabase`, `version = 1`)

```kotlin
package com.babycam.core.data.db

import androidx.room.*

@Entity(
    tableName = "cameras",
    indices = [Index(value = ["sortOrder"]), Index(value = ["host", "onvifPort"], unique = true)]
)
data class CameraEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val enabled: Boolean,
    val host: String,
    val onvifPort: Int,
    val username: String,
    val requiresPasswordReentry: Boolean = false,
    val clockOffsetMs: Long = 0L,
    val mainStreamUri: String,
    val subStreamUri: String,
    val mainProfileToken: String?,
    val subProfileToken: String?,
    val ptzSupported: Boolean,
    val ptzProfileToken: String?,
    val ptzTimeoutSupported: Boolean = true,
    val ptzPanMin: Float = -1f,
    val ptzPanMax: Float = 1f,
    val ptzTiltMin: Float = -1f,
    val ptzTiltMax: Float = 1f,
    val onvifMotionSupported: Boolean,
    val tapoCameraName: String,
    val tapoAliasesJson: String,          // JSON array of strings
    val tapoKeywordsJson: String,         // JSON array of strings
    val tapoNegativeKeywordsJson: String, // JSON array of strings
    val sortOrder: Int
)

/**
 * Dedicated credential table (single source of truth for encrypted passwords).
 * Separating credentials from CameraEntity ensures Merge+REDACTED upserts never clobber
 * existing passwords, while Replace/Delete automatically purges credentials via ON DELETE CASCADE.
 */
@Entity(
    tableName = "camera_credentials",
    foreignKeys = [
        ForeignKey(
            entity = CameraEntity::class,
            parentColumns = ["id"],
            childColumns = ["cameraId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class CameraCredentialEntity(
    @PrimaryKey val cameraId: String,
    val encryptedPasswordBase64: String,  // AES-GCM ciphertext
    val passwordIvBase64: String          // 12-byte GCM IV
)

@Entity(
    tableName = "camera_schedules",
    foreignKeys = [
        ForeignKey(
            entity = CameraEntity::class,
            parentColumns = ["id"],
            childColumns = ["cameraId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["cameraId"]), Index(value = ["enabled"])]
)
data class CameraScheduleEntity(
    @PrimaryKey val id: String,
    val cameraId: String,
    val name: String,
    val enabled: Boolean,
    val activeDaysMask: Int,              // Strictly ISO: 1 shl (dayOfWeek.value - 1) => MON=1..SUN=64
    val startMinuteOfDay: Int,            // 0..1439
    val endMinuteOfDay: Int,              // 0..1439 (may equal startMinuteOfDay iff isAllDay == true)
    val isAllDay: Boolean = false,        // Static 24h window on activeDays (no override semantics)
    val triggersMask: Int                 // Bit 0 = TAPO_BABY_CRY, Bit 1 = ONVIF_MOTION
)

@Entity(
    tableName = "alert_logs",
    foreignKeys = [
        ForeignKey(
            entity = CameraEntity::class,
            parentColumns = ["id"],
            childColumns = ["cameraId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["timestampMs"]),
        Index(value = ["cameraId", "timestampMs"]),
        Index(value = ["outcome"])
    ]
)
data class AlertLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long,
    val triggerType: String,              // "TAPO_BABY_CRY" | "ONVIF_MOTION"
    val cameraId: String?,
    val cameraNameSnapshot: String?,
    val scheduleId: String?,
    val outcome: String,
    val reasonDetail: String,
    val rawTitle: String?,                // Capped at 512 chars
    val rawText: String?,                 // Capped at 512 chars
    val rawBigText: String?,              // Capped at 512 chars
    val rawSubText: String?,              // Capped at 512 chars
    val rawTextLinesJson: String?         // JSON array, max 10 lines x 512 chars
)
```

#### Android Keystore AES-GCM Credential Wrapper & Corruption Recovery

`androidx.security:security-crypto` (`EncryptedSharedPreferences`) is deprecated and suffers from Keystore Tink keyset corruption on some custom ROMs. Instead, `CredentialVault` uses a direct **Android Keystore `AES/GCM/NoPadding` wrapper** paired strictly with the `camera_credentials` Room table:
- Key alias: `"babycam_camera_cred_master_v1"` generated via `KeyGenParameterSpec` (`PURPOSE_ENCRYPT or PURPOSE_DECRYPT`, `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`, `256`-bit key, `setUserAuthenticationRequired(false)` so `BootAndUpdateReceiver` and background `PullPoint` subscribers can decrypt credentials after reboot without user unlock).
- Each password encrypts with a fresh 12-byte random GCM IV and stores `(encryptedPasswordBase64, passwordIvBase64)` in `camera_credentials` with `cameraId` bound as GCM AAD (`cipher.updateAAD(cameraId.toByteArray(UTF_8))`).
- **Corruption / LineageOS OTA Recovery**: `readPassword(cameraId)` catches `GeneralSecurityException` (`AEADBadTagException`, `KeyPermanentlyInvalidatedException`, `UnrecoverableKeyException`) and returns `CredentialReadResult.Corrupted(e)`. On `Corrupted`, the camera is marked `requiresPasswordReentry = true`, its ONVIF `PullPoint` supervisor pauses (preventing camera account lockouts from bad auth loops), the Setup Checklist surfaces a banner, and the next `savePassword()` lazily regenerates the master key if missing/invalidated.

#### DataStore Preferences Schema (`UserPreferences` — Maps 1:1 to JSON `appPreferences`)

```kotlin
data class UserPreferences(
    val monitoringEnabled: Boolean = true,
    val tapoPackageName: String = "com.tplink.iot",
    val triggerDebounceSeconds: Int = 10,          // Bounded 1..60s per (cameraId, triggerType)
    val holdCpuWakeLockWhileMonitoring: Boolean = false,
    val defaultSplitAutoAudioCameraId: String? = null, // Preferred initial audio tile on MANUAL_VIEWING split open
    val alertLogMaxEntries: Int = 500,
    val alertLogRetentionDays: Int = 30,
    val logIgnoredTapoSummaries: Boolean = false   // Opt-in diagnostic toggle for debugging Tapo notification changes
)
```

> **Transient Session Quality State**: Per-camera `StreamQualityMode` (`AUTO`, `FORCED_HD`, `FORCED_SD`) overrides are **not** persisted in `UserPreferences`; they live transiently in `WakeAlertStateMachine` (`qualityOverrides: Map<String, StreamQualityMode>`) and reset to `AUTO` whenever the system transitions to `IDLE_SCREEN_OFF`.

---

### 1.6 Kotlin + Media3/ExoPlayer vs. Native C/C++ (NDK/JNI) Engineering Evaluation

#### Architecture Options Evaluated

1. **Option A — Kotlin + Jetpack Compose + Jetpack Media3 `>= 1.5.1` (`media3-exoplayer-rtsp` + `media3-muxer`) + Pure-Kotlin ONVIF/G.711 Fallback**
2. **Option B — Kotlin + Jetpack Compose UI + Native C/C++ Media Engine (Prebuilt `org.videolan.android:libvlc-all` AAR or custom `FFmpeg` JNI)**
3. **Option C — Full Native C++ Network, ONVIF, & Media Stack via JNI**

#### Concrete Trade-Off Matrix

| Engineering Dimension | Option A: Kotlin + Media3 `>= 1.5.1` (Zero NDK) | Option B: Kotlin/Compose + Native `libVLC` / `FFmpeg` | Option C: Full Native C++ Stack |
|---|---|---|---|
| **Wake-to-First-Frame & Glass-to-Glass Latency** | **~800–2500 ms** on Tapo C200 LAN (dominated by Tapo's ~1–2 s H.264 IDR/GOP keyframe interval + RTSP `DESCRIBE`/`SETUP`/`PLAY`) using RTP-over-TCP, valid `DefaultLoadControl` (`minBufferMs = 500`, `maxBufferMs = 1500`, `bufferForPlaybackMs = 200`, `bufferForPlaybackAfterRebufferMs = 400`), and hardware `MediaCodec` H.264 decode. | **~700–2200 ms** with `libVLC --network-caching=300` / `FFmpeg` `-fflags nobuffer`. Marginally lower jitter floor, still bounded by camera IDR interval. | Same as Option B; ONVIF XML/HTTP in C++ yields zero latency gain over Kotlin/OkHttp. |
| **>2 Concurrent Cameras & Hardware `MediaCodec` Limits** | Typical older/mid-range Android SoCs (Snapdragon 662/665/730 running LineageOS 22.1+) support **3–4 concurrent hardware H.264 decoders** at SD (`640x360`/`640x480`). Mitigated via SD sub-streams in split-screen, `DefaultRenderersFactory.setEnableDecoderFallback(true)`, and Media3 software decoder (`c2.android.avc.decoder`) fallback on `ERROR_INSUFFICIENT_RESOURCE`. | `FFmpeg` software `libavcodec` has no hardware instance cap, easily decoding 6+ SD streams, OR can use `MediaCodec` via `AVHWDeviceContext`. | Same as Option B. |
| **Battery & Thermal Efficiency (24/7 Charger Phone)** | **Optimal**: Hardware `MediaCodec` consumes ~3–5× less power/heat than software `libavcodec` during active viewing; zero stream/decode work occurs when screen is off (`IDLE_SCREEN_OFF`). | Software `libavcodec` across 3–4 cameras elevates SoC temperature noticeably on a continuously plugged-in phone; hardware MediaCodec via FFmpeg is fragile across LineageOS vendor blobs. | Same as Option B. |
| **G.711 PCMU / PCMA Audio & Tapo Proprietary SDP** | **Zero NDK required**: Android 15 (AOSP/LineageOS 22.1+) ships built-in `c2.android.g711.mlaw.decoder` / `c2.android.g711.alaw.decoder` and `media3-exoplayer-rtsp` maps `PCMU`/`PCMA` via `RtpPcmReader`. Backed by a **~100-line pure-Kotlin ITU-T G.711 lookup-table fallback `DecoderAudioRenderer`** if a stripped ROM omits G.711 `MediaCodec`. Pinning **`androidx.media3 >= 1.5.1`** fixes Tapo's non-standard `m=application/TP-Link` SDP crash (`androidx/media#1472`), reinforced by an SDP sanitizer shim in `:core:streaming`. *(We explicitly do **not** rely on `media3-decoder-ffmpeg`, which is not published on Google Maven and would require an NDK/FFmpeg build.)* | `libVLC` / `FFmpeg` decode PCMU, PCMA, AAC, ADPCM, and G.726 and tolerate non-standard vendor RTSP/SDP quirks out of the box. | Same as Option B. |
| **RTSP Quirks & Packet-Teed MP4 Recording** | `RtspMediaSource.Factory().setForceUseRtpTcp(true)` fixes Wi-Fi UDP drops; `androidx.media3:media3-muxer` (`FragmentedMp4Muxer` + `AnnexBToAvccConverter.DEFAULT`) provides crash-resilient MP4 recording, though teeing via `@UnstableApi WrappingMediaSource` couples to internal Media3 APIs across upgrades. | **Genuine native advantage**: `libVLC` (`live555`) / `FFmpeg` (`libavformat`) handle broken RTSP `SETUP`/keepalive firmware more forgivingly and decouple RTSP demux/MP4 remux cleanly from UI renderers. | Same as Option B. |
| **Maintenance, APK Size, JNI Crash Risk & Testability** | **Lowest risk**: 100% memory-safe Kotlin, zero NDK/JNI/LGPL compilation, small APK (~10–15 MB), trivial Compose lifecycle integration, fast JVM unit testing. | Prebuilt `org.videolan.android:libvlc-all` Maven AAR avoids NDK compilation (+35–50 MB multi-ABI APK), while custom FFmpeg JNI adds build complexity and JNI `SIGSEGV` risk. | **Highest cost**: Reinvents HTTP/XML/WakeLock/Compose integration in C++ with zero benefit for infrequent ONVIF SOAP calls. |

#### Decisive Architectural Recommendation

1. **Primary Stack — 100% Memory-Safe Kotlin + Jetpack Compose + Media3 `>= 1.5.1` (Zero NDK)**:
   - Use **Kotlin** exclusively for ONVIF WS-Discovery, SOAP/HTTP, WS-Security, `PullPoint`, scheduling, state machine, notifications, and Compose UI (C++ offers zero measurable responsiveness or battery benefit for infrequent control-plane XML/HTTP traffic).
   - Use **Media3 `>= 1.5.1` (`ExoPlayer` RTSP + `FragmentedMp4Muxer`)** behind the `StreamPlayer` interface (`:core:streaming`) with **RTP-over-TCP forced**, valid `DefaultLoadControl(500, 1500, 200, 400)`, hardware `MediaCodec` video decoding, built-in `c2.android.g711.*` + pure-Kotlin G.711 lookup-table fallback `DecoderAudioRenderer`, and an SDP sanitizer shim verified against real Tapo C200 captures in **Phase 0**.
2. **Swappable Prebuilt Native Fallback Path (Zero-NDK Opt-In)**:
   - Because `:app` interacts solely with `StreamPlayer` and `StreamPlayerFactory`, a `LibVlcStreamPlayer` backed by the prebuilt `org.videolan.android:libvlc-all` AAR (no NDK toolchain required) can be plugged in later as an opt-in per-camera fallback engine if a specific non-Tapo camera breaks Media3's RTSP parser.

#### 1.6.1 ONVIF Protocol Layer: Custom Kotlin vs. C++ (NDK) vs. 3rd-Party Libraries

Because BabyCam requires only **~12 discrete ONVIF RPCs** (WS-Discovery, `GetSystemDateAndTime`, `GetServices`/`GetCapabilities`, Media1+Media2 `GetProfiles`/`GetStreamUri`, pan/tilt-only PTZ `GetConfigurationOptions`/`ContinuousMove`/`Stop`, and `PullPoint` `Create`/`PullMessages`/`Renew`/`Unsubscribe`)—with **high Tapo C200 quirk density**—the three implementation strategies were audited against the live JVM/Android and C/C++ ecosystems:

| Option | Coverage & Tapo Quirk Fit | Android 15+ / Latency / Battery | Verdict |
|---|---|---|---|
| **1. Custom Kotlin (`:core:onvif`)** | **6 / 6 (100%)** in ~1,720 prod LOC + ~1,450 test LOC; first-class control over `127.0.0.1` `SubscriptionReference`, `Initialized` seed-only, `1 s` early-EOF floor, `Call.cancel()` PTZ preemption, `LocalSubnetValidator`, and E2 preset exclusion. | **Optimal**: `< 0.5 ms` XML parse (vs `20–150 ms` Tapo LAN RTT), `< 1%` idle CPU in kernel `epoll`, zero NDK, ~0 MB APK delta, pure-JVM `MockWebServer` tests. | **STRONGLY RECOMMENDED (Primary Choice)** |
| **2. Custom C++ (NDK/JNI)** | Same theoretical coverage, but ~3,500–5,000 LOC C++/JNI/CMake and slow turnaround on Tapo quirks. | **Zero measurable gain** (`< 0.4 ms` saved on LAN RTT; identical kernel TCP wait power); breaks zero-NDK build (`+8–18 MB` multi-ABI), still requires Kotlin for `MulticastLock` & `Network.getNetworkHandle()`/`android_setsocknetwork()`, adds JNI `SIGSEGV` risk and breaks pure-JVM testing. | **REJECT** |
| **3. Existing 3rd-Party Libraries** | **0 libraries** cleanly cover all 6 areas + Tapo quirks:<br>• `sproctor/ONVIF-Camera-Kotlin` (MIT, active `2.2.1`/`3.0.0-alpha`): Media1+Media2 + Discovery, **missing PTZ & PullPoint**, pulls in Ktor.<br>• `Hyeon-moGu/onvif-java` (Apache-2.0, active `1.4.1`, ~16 stars): Media1/PTZ/PullPoint, lacks Media2 confirmation, Android Wi-Fi binding, `Call.cancel()` preemption, `MonotonicClock`, `LocalSubnetValidator`, and Tapo PullPoint quirks.<br>• `rvi/ONVIFCameraAndroid` (abandoned 2018), `RootSoft/ONVIF-Java` (archived 2021, no PTZ/PullPoint), `milg0/onvif-java-lib` & `fpompermaier/onvif` (abandoned + **broken on Android** due to JAXB/SAAJ/CXF).<br>• C/C++: `gSOAP` (GPLv2/commercial, rigid WSDL parsers choke on Tapo XML, NDK/OpenSSL); `sr99622/libonvif` (active codebase is Python; legacy C unmaintained); `koynovst/onvif_srvd` (camera server, not client). | Extra HTTP stacks or NDK/GPL overhead; patching around Tapo quirks & E1/E2 costs more than writing `:core:onvif`. | **REJECT for runtime use** (cross-check SOAP/Tapo fixtures from `sproctor/ONVIF-Camera-Kotlin`, `Hyeon-moGu/onvif-java`, and `python-onvif-zeep-async` during Phase 0 only) |

---

## 2. Section 2 — Multi-Camera ONVIF & RTSP Streaming Architecture (R2)

### 2.1 Multi-Camera Capacity (>2 Cameras) & Hardware Decoder Fallback

BabyCam supports **`1..N` (`N > 2`, designed for 3–8+ cameras)** simultaneously in split-screen:
- **Sub-Stream (SD) Discipline in Split-Screen**: When displaying >1 camera in split-screen (`AUTO` mode), every camera uses its ONVIF `subStreamUri` (typically `640x360` or `640x480` @ 15 fps, ~300–512 kbps), keeping total Wi-Fi throughput under ~2.5 Mbps for 4–6 cameras and fitting within typical 3–4 hardware `MediaCodec` decoder pools.
- **Staggered Startup**: Players initialize with a `75 ms` stagger to avoid simultaneous RTSP TCP handshake + keyframe decode spikes on wake.
- **Single-`AudioTrack` Split-Screen Discipline**: Every `ExoPlayer` instance MUST configure `exoPlayer.setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)` so concurrent split-screen tiles never duck each other via `AudioManager`. Furthermore, rather than leaving `N` audio decoders and `AudioFlinger` `AudioTrack`s open at `volume = 0.0f` across 4–8 tiles, `AudioFocusController` sets `TrackSelectionParameters.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)` on every non-focused tile (unless that tile is actively MP4-recording)—keeping at most **1 `AudioTrack`** open during split-screen viewing (and **0** when screen is off).
- **Runtime `MediaCodec` Exhaustion Fallback**:
  1. Configure `DefaultRenderersFactory(context).setEnableDecoderFallback(true)` so Media3 automatically falls back from hardware to software decoders on `DecoderInitializationException` without dropping the RTSP TCP session.
  2. If a runtime `MediaCodec.CodecException` (`ERROR_INSUFFICIENT_RESOURCE` or `isRecoverable == false` under multi-instance contention) occurs mid-playback, `Media3StreamPlayer` rebuilds the `ExoPlayer` instance with a software-only `MediaCodecSelector` filtering Media3's `androidx.media3.exoplayer.mediacodec.MediaCodecInfo` fields `codecInfo.softwareOnly || !codecInfo.hardwareAccelerated` (guarded against HW→SW→HW oscillation loops; note that 1080p H.265 software decode can overwhelm older SoCs, so software fallback stays on `SD_SUB` unless user forces HD).
  3. If both hardware and software decoders fail (e.g., 8+ cameras on a 2 GB RAM device), only that tile transitions to `PlayerPlaybackState.ERROR` with an inline *"Tap to Retry / Stream Paused"* tile overlay—**never crashing or stalling other camera tiles**.
- **Frozen-Frame Staleness Watchdog (Baby Monitor Safety Critical)**: RTSP over TCP can silently hang while `ExoPlayer` stays in `STATE_READY` showing the last decoded video frame—which looks like a peacefully sleeping baby. Attach `VideoFrameMetadataListener` to record `lastRenderedFrameElapsedMs` (via `MonotonicClock`) per tile; if no new frame renders for `> 5 s` while `state == PLAYING`, transition the tile to `PlayerPlaybackState.STALLED`, display an unmistakable amber **"Stream Stalled — Reconnecting..."** overlay, and run bounded RTSP reconnect (`2s -> 4s -> 8s -> 15s -> 30s` with jitter).
- **`> 6` Camera `LazyVerticalGrid` Viewport & Alert Pinning**: In scrollable `> 6` camera grids, sort split-screen tiles with `activeAlertCameraIds` (most recent first) pinned to the top of the grid so an alerting Camera #7 is never hidden off-screen, and detach/stop decoders for tiles scrolled outside the active viewport so off-screen tiles do not churn Tapo RTSP sessions or exhaust `MediaCodec` slots.

---

### 2.2 ONVIF WS-Discovery & Manual Fallback

#### WS-Discovery Sequence

```text
User / Setup UI           OnvifDiscoveryClient           WifiManager             LAN (239.255.255.250:3702)
      |                             |                         |                              |
      |-- discover(timeout=3.5s) -->|                         |                              |
      |                             |-- MulticastLock.acquire |                              |
      |                             |-- bind MulticastSocket to TRANSPORT_WIFI IPv4 interface|
      |                             |-- send typed + untyped SOAP Probes ------------------->|
      |                             |<--- ProbeMatches (Cam 1: XAddrs, Scopes) --------------|
      |                             |<--- ProbeMatches (Cam 2: XAddrs, Scopes) --------------|
      |                             | (repeat probes at t=1.2s for UDP loss resilience)      |
      |                             |-- deduplicate by EndpointReference / IP:Port           |
      |                             |-- finally: close socket + MulticastLock.release()      |
      |<-- List<DiscoveredCamera> --|                         |                              |
```

- **Active Wi-Fi Interface Binding, Socket Hygiene & Dual Probes**: `OnvifDiscoveryClient` resolves the active `NetworkCapabilities.TRANSPORT_WIFI` `Network` via `ConnectivityManager`, binds a `MulticastSocket` to `InetSocketAddress(wifiIpv4Addr, 0)` (ephemeral port `0`, never port `3702` which collides with OS/other apps), sets receive buffer `>= 16 KB` (up to `65507` bytes so multi-scope `ProbeMatches` never silently truncate), calls `wifiNetwork.bindSocket(multicastSocket)` and `multicastSocket.setNetworkInterface(wifiInterface)`, transmits **both** a typed `dn:NetworkVideoTransmitter` probe and an untyped `<d:Probe/>` (regenerating a fresh `wsa:MessageID` on the `t = 1.2 s` retry), and filters `XAddrs` through `LocalSubnetValidator` (rejecting `127.0.0.1`, `169.254.x.x` link-local when non-routable, IPv6-only, or public WAN addresses).

#### WS-Discovery SOAP Probe Template

```xml
<?xml version="1.0" encoding="UTF-8"?>
<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"
            xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"
            xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"
            xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
  <e:Header>
    <w:MessageID>uuid:{{UUID}}</w:MessageID>
    <w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>
    <w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>
  </e:Header>
  <e:Body>
    <d:Probe>
      <d:Types>dn:NetworkVideoTransmitter</d:Types>
    </d:Probe>
  </e:Body>
</e:Envelope>
```

#### Manual Fallback
Routers with AP isolation, mesh VLANs, or dropped IGMP multicast frequently block UDP `239.255.255.250:3702`. The Add Camera screen always provides **Manual Entry**:
- **Host / IP** (e.g., `192.168.1.50`)
- **ONVIF Port** with quick-pick chips for **`2020` (TP-Link Tapo default)**, `80`, `8000`, `8080`, or custom port
- **Username & Password** (Camera Account credentials, distinct from Tapo cloud login)
- **Optional Direct Main/Sub RTSP URI Overrides** (e.g., `rtsp://192.168.1.50:554/stream1` and `/stream2`) if a camera exposes RTSP without functioning ONVIF Media endpoints.

---

### 2.3 ONVIF Clock-Skew Compensation, Auth, Media Profiles & Stream URIs

#### Onboarding & Auth Sequence

1. **Clock-Skew Probe (Unauthenticated) & Auto-Resync**: Call `tds:GetSystemDateAndTime` on `/onvif/device_service` (preferring `UTCDateTime`, falling back to `LocalDateTime` + POSIX `TimeZone` offset if `UTCDateTime` is absent). Compute `clockOffsetMs = cameraUtcMillis - systemUtcMillis` and **persist it in `CameraEntity.clockOffsetMs`** (plus in-memory cache). If an internet-less camera power-cycles and resets its RTC (causing `HTTP 401`, `wsse:FailedAuthentication`, or `Sender:NotAuthorized`), automatically re-run `GetSystemDateAndTime` (rate-limited to once per `60 s` per camera) and retry once before marking credentials invalid.
2. **WS-Security `UsernameToken` Header & Auth Caching**:
   - Generate 16 random bytes -> `nonceBytes`.
   - Format `createdIso` using `DateTimeFormatter.ISO_INSTANT` on `Instant.now().plusMillis(clockOffsetMs).truncatedTo(ChronoUnit.SECONDS)` (never locale-dependent `SimpleDateFormat`).
   - Compute `PasswordDigest = Base64(SHA1(nonceBytes + createdIso.toByteArray(UTF_8) + password.toByteArray(UTF_8)))` (hashing raw `nonceBytes`, base64-encoding in XML).
   - Emit explicit attributes required by strict ONVIF/Tapo stacks:
     - `<wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">`
     - `<wsse:Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">`
   - Cache each camera's negotiated auth mode (WS-Security vs. HTTP Digest) in memory so interactive PTZ commands avoid extra 401 challenge round trips.
3. **Custom RFC 2617/7616 HTTP Digest Authenticator (`OnvifDigestAuthenticator`)**: OkHttp does **not** ship a built-in `DigestAuthenticator`, and third-party `io.github.rburgst:okhttp-digest:3.1.1` primarily targets RFC 2617 (`MD5`) and does not coordinate cleanly with BabyCam's WS-Security clock-skew auto-resync cache. Implement a lean ~180-LOC pure-Kotlin `OnvifDigestAuthenticator` (`okhttp3.Authenticator`) supporting `qop="auth"`, `nc`, `cnonce`, `MD5`/`SHA-256`, `stale=true` one-shot retry, and strict wrong-password loop break (aborting after 1 retry when `stale != true`). Configure OkHttp with `followRedirects(false)` / `LocalSubnetValidator` so a misbehaving device can never redirect outside the home LAN.
4. **Capabilities, Media (`trt` vs `tr2`) & XML Hardening**:
   - **Pre-Parse DTD/Entity Rejection + Pull-Parser Guard**: Compliant with SOAP 1.2 Part 1 §5 (which prohibits DTDs in SOAP messages), reject any response body `> 256 KB` or containing `<!DOCTYPE` / `<!ENTITY` (case-insensitive) *before* invoking `XmlPullParser` (closing `KXmlParser` internal-entity "Billion Laughs" expansion even when `FEATURE_PROCESS_DOCDECL = false`).
   - **Mandatory XML Escaping on Outbound Templates**: Strictly XML-escape (`& < > " '`) every interpolated value in outbound SOAP templates—especially `<wsse:Username>`, `<tptz:ProfileToken>`, and verbatim `<wsa:To>` URLs (whose query strings frequently contain `&`, e.g., `?Idx=0&foo=1`). Match inbound response elements by local name (ignoring camera-chosen prefixes).
   - Call `tds:GetServices` (fallback `tds:GetCapabilities`) to resolve exact service XAddrs for **Media2 (`tr2`, `http://www.onvif.org/ver20/media/wsdl`)** / **Media1 (`trt`, `http://www.onvif.org/ver10/media/wsdl`)**, **PTZ (`tptz`)**, and **Events (`tev`)** (normalizing hosts/ports through `LocalSubnetValidator`).
   - Call `GetProfiles` -> rank profiles by `VideoEncoderConfiguration.Resolution` (`width * height`) and `RateControl.BitrateLimit`. Highest resolution = **Main (HD)**, lowest viable resolution (>= `320x240`) = **Sub (SD)**, with user override dropdown in Camera Setup.
   - Call `GetStreamUri` using the matching Media schema:
     - **Media1 (`trt:GetStreamUri`)**: passes `<trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup>` + `<trt:ProfileToken>`.
     - **Media2 (`tr2:GetStreamUri`)**: passes `<tr2:Protocol>RTSP</tr2:Protocol>` + `<tr2:ProfileToken>` (no `StreamSetup` wrapper).
5. **Credential Injection & Comprehensive Log Redaction**:
   - Store bare RTSP URI in `CameraEntity` without embedded password; `RtspUriSigner` parses the URI, **strips any pre-existing `userInfo`**, and injects strict **RFC 3986 percent-encoded** `username:password@` (`%20` for spaces, never `URLEncoder`'s `+`, and verify special characters `@ : / # % +` against Media3 `RtspClient` Digest auth in Phase 0).
   - **Log Redaction Policy**: All HTTP/RTSP/ONVIF loggers **and caught ExoPlayer/OkHttp exception messages** pass through `LogSanitizer.redact()` stripping `rtsp://user:pass@`, `<wsse:Username>`, `<wsse:Password>`, `<wsse:Nonce>`, `Authorization:`, `Proxy-Authorization:`, and `Digest username=`.

---

### 2.4 ONVIF PTZ Control (Pan/Tilt Only — Crib-Safe Hardening)

- **Capability & Range Discovery (`tptz:GetConfigurationOptions`)**: `ptzSupported` is `true` only if `GetServices`/`GetCapabilities` exposes `tptz` AND the active profile includes a non-null `PTZConfiguration` (`ProfileToken`). During onboarding, call `tptz:GetConfigurationOptions` to discover actual `ContinuousPanTiltVelocitySpace` `XRange`/`YRange` (defaulting to `-1f..1f`) and `PTZTimeout` support (`ptzTimeoutSupported`). If a camera rejects `<tptz:Timeout>` with a SOAP fault at runtime (common on Tapo C200), persist `ptzTimeoutSupported = false` and automatically omit `<tptz:Timeout>` on subsequent moves.
- **Explicit Exclusion (E2)**: Zero preset UI, zero patrol/tour logic (`GotoPreset`, `SetPreset`, `RemovePreset`, `GetPresets`, `GotoHomePosition`, `SetHomePosition`, `GetPresetTours`, `OperatePresetTour` are never implemented).
- **Non-Flooding Control Loop, Preemptive Stop & Dead-Man Safety**:
  - Compose `PtzControlOverlay` renders an on-screen 8-way D-pad + drag joystick tracking a **single active `pointerId`** (so lifting a second finger off Mute cannot disrupt or miss the joystick release), mapping input above a `0.15f` deadzone onto the camera's discovered `[panMin..panMax]` / `[tiltMin..tiltMax]` range with a crib-safe default speed cap.
  - **No 10 Hz Flood**: `ContinuousMove` is a *velocity* command, not a step command—flooding 10 SOAP requests/s queues behind Tapo C200's slow embedded HTTP daemon and causes severe pan overshoot. Instead, send `ContinuousMove` **only on initial press, on significant vector change (`|Δx| >= 0.15 || |Δy| >= 0.15`), and as a `1.5 s` keepalive heartbeat** while actively held and window-focused.
  - **Fast Timeouts, Preemptive `Call.cancel()` & 3× Retried `Stop`**:
    - PTZ requests use dedicated short HTTP timeouts (`connect = 1_500 ms`, `read = 2_000 ms`) and increment a monotonic `moveEpoch` counter.
    - **Dead-Man Triggers**: Trigger immediate stop on `PointerEventType.Release`, `Cancel`, **`onWindowFocusChanged(false)`** (catches notification-shade pull-down or system dialog where `ON_PAUSE` does not fire!), `Lifecycle.Event.ON_PAUSE`, `DisposableEffect.onDispose`, configuration change, `SETTINGS_GUARD`, `SCREEN_OFF_DETECTED`, or the **`2 s` app-side dead-man watchdog** (heartbeat-renewed while actively held).
    - **Guaranteed Stop Execution**: Increment `moveEpoch`, immediately invoke **`activeMoveCall?.cancel()`** on OkHttp (so `Stop` never blocks behind a stalled `ContinuousMove`), drop queued moves, and send `tptz:Stop(PanTilt = true, Zoom = false)` inside `withContext(NonCancellable)` with **3× retry (`0 ms`, `150 ms`, `400 ms`)** and `Connection: close` on socket error so a dropped packet never leaves the camera spinning into an end-stop.

```xml
<!-- tptz:ContinuousMove (Pan/Tilt Only; <tptz:Timeout> included only if ptzTimeoutSupported == true) -->
<tptz:ContinuousMove xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"
                     xmlns:tt="http://www.onvif.org/ver10/schema">
  <tptz:ProfileToken>{{PROFILE_TOKEN}}</tptz:ProfileToken>
  <tptz:Velocity>
    <tt:PanTilt x="{{PAN_X}}" y="{{TILT_Y}}"/>
  </tptz:Velocity>
  <tptz:Timeout>PT2S</tptz:Timeout>
</tptz:ContinuousMove>

<!-- tptz:Stop -->
<tptz:Stop xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl">
  <tptz:ProfileToken>{{PROFILE_TOKEN}}</tptz:ProfileToken>
  <tptz:PanTilt>true</tptz:PanTilt>
  <tptz:Zoom>false</tptz:Zoom>
</tptz:Stop>
```

---

### 2.5 Split-Screen, Full-Screen, Orientation, RTSP Transport & Rendering

#### RTSP Transport, Tapo SDP Sanitizer & Audio Codec Policy
- **RTP-over-TCP Default**: `RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(7_000L)` avoids Wi-Fi UDP packet loss and tolerates 2.4 GHz congestion spikes, paired with the `5 s` frozen-frame watchdog (§2.1).
- **Tapo Proprietary SDP Handling**: Pin `androidx.media3 >= 1.5.1` (includes `androidx/media#1472` fix skipping unknown `m=application/TP-Link` SDP sections) and maintain a small SDP sanitizer shim in `:core:streaming` validated against real Tapo C200 `DESCRIBE` traces in Phase 0.
- **G.711 PCMU / PCMA Audio (Zero NDK)**: Uses Android 15's built-in `c2.android.g711.mlaw.decoder` / `c2.android.g711.alaw.decoder` via `MediaCodecAudioRenderer` + Media3's `RtpPcmReader`, backed by a ~100-line pure-Kotlin ITU-T G.711 lookup-table fallback `DecoderAudioRenderer` if `MediaCodecList` reports no G.711 codec on a stripped ROM.

#### Adaptive Split-Screen Grid (Portrait & Landscape, 1..N Cameras)

| Enabled Camera Count (`N`) | Portrait Grid (`cols x rows`) | Landscape Grid (`cols x rows`) | Scrolling / Overflow |
|---|---|---|---|
| `1` | `1 x 1` | `1 x 1` | None |
| `2` | `1 x 2` (stacked) | `2 x 1` (side-by-side) | None |
| `3`–`4` | `2 x 2` | `2 x 2` | None |
| `5`–`6` | `2 x 3` | `3 x 2` | None |
| `> 6` | `2` columns, scrollable vertical grid | `3` columns, scrollable vertical grid | LazyVerticalGrid with `16:9` aspect tiles |

- **Overlays per Tile**: Camera name badge, live `SD`/`HD` pill, pulsing red/amber **Alert Badge** if camera is in `activeAlertCameraIds`, speaker icon if this tile holds `activeAudioCameraId`, and tap-to-full-screen / tap-speaker-to-focus-audio.
- **Single-Camera Full-Screen & Rotation Continuity**: Supports both Portrait (video centered/fit + collapsible PTZ & tappable camera cards below) and Landscape (large video with collapsible right drawer toggling between camera cards and PTZ). Because `MonitorActivity` declares `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden"` and guards `onStop()` with `if (!isChangingConfigurations)`, rotating between Portrait and Landscape (or Sunset dark-mode switches) recomposes the Compose layout in place without tearing down or rebuffering RTSP streams.

#### Quality Policy & Clean Stream Switching

| Layout Mode | `StreamQualityMode.AUTO` | `FORCED_HD` | `FORCED_SD` |
|---|---|---|---|
| **Split-Screen** | **`SD_SUB`** (all tiles) | `HD_MAIN` (selected camera only in split, or per-camera override; warns if >2 HD streams risk decoder limit) | `SD_SUB` |
| **Full-Screen** | **`HD_MAIN`** (focused camera) | `HD_MAIN` | `SD_SUB` |

- **Override Reset Semantics & Recording Tier Lock**: Manual per-camera `FORCED_HD` / `FORCED_SD` override lives transiently in `WakeAlertStateMachine` (`qualityOverrides`) for the active viewing session and resets to `AUTO` when the app returns to `IDLE_SCREEN_OFF` (sleep). While `cameraId` has `isRecording == true`, `RtspStreamManager` **locks** that camera's active tier (`HD_MAIN` or `SD_SUB`) across Split <-> Full-Screen transitions (displaying a *"Tier locked while recording"* chip) so mid-stream SPS/PPS changes never corrupt an active MP4 capture.
- **Tapo 2-Session Discipline on `SD_SUB <-> HD_MAIN` Switch & `401` Recovery**: Tapo C200 hardware enforces a strict **2–3 concurrent RTSP session limit** across all clients (official Tapo app, NVR, BabyCam), and often reports slot exhaustion as `HTTP/RTSP 401 Unauthorized`. Swapping `MediaItem` directly can overlap the new `DESCRIBE`/`SETUP` with asynchronous `TEARDOWN` of the old socket, transiently consuming 2 slots. Therefore, `Media3StreamPlayer` serializes tier switches: (1) capture & display a faded last-frame overlay so the tile does not flash black, (2) mute -> `exoPlayer.stop()` / await TCP `TEARDOWN` socket close, (3) wait `300 ms` slot-release settle, (4) `setMediaItem(newUri)` + `prepare()` + `play()`, clearing the overlay on `onRenderedFirstFrame`. On repeated `401` errors after a Wi-Fi flap (where Tapo holds zombie sockets for ~30–60 s), use capped jittered backoff (`2s -> 4s -> 8s -> 15s -> 30s`) and show *"Auth failed or camera RTSP stream limit reached — close other live views"* rather than tight-looping.

#### Compose Rendering Surface Analysis on Android 15 (API 35): `TextureView` vs `SurfaceView`

| Factor on Android 15 (API 35) | `SurfaceView` / `AndroidExternalSurface` | `TextureView` / `AndroidEmbeddedExternalSurface` (Chosen Default) |
|---|---|---|
| **Multi-Tile Compose Z-Ordering & Clipping** | `SurfaceView` punches a separate hardware layer; rounded corners, scrollable `>6` camera grids, animated transitions, and translucent overlays require extra synchronization and can clip awkwardly during scroll. | Participates as a standard GPU-composited layer inside Compose; zero hole-punch artifacts, clean rounded borders, safe scrolling for >6 cameras, crisp overlay Z-ordering. |
| **Rotation & Orientation Transitions** | Surface resize on Portrait <-> Landscape can transiently flash during layout animations. | Transforms smoothly with Compose layout bounds (note: clear/mask stale previous-camera frames until `onRenderedFirstFrame`). |
| **Power & Hardware Overlay** | Uses HWC overlay (slightly lower GPU composition power). | Uses 1 GPU composition pass (`SurfaceTexture`); negligible delta on a plugged-in charger phone, especially since screen is off (`IDLE_SCREEN_OFF`) most of the night. |
| **Snapshot Capture Compatibility** | Requires asynchronous `PixelCopy.request(surfaceView, ...)` (fails if surface is detached or obscured). | Supports `textureView.getBitmap(videoWidth.coerceAtMost(1920), videoHeight.coerceAtMost(1080))` (guarded by `textureView.isAvailable && bitmap != null`, preserving native video resolution rather than shrunk grid-tile pixels) or `PixelCopy` on a dedicated `HandlerThread`. |

**Decision**: Use **`TextureView`** inside Compose `AndroidView` as the primary video surface on Android 15 to guarantee clean multi-camera grid clipping/Z-order and reliable native-resolution frame snapshots, while keeping `attachSurface(surfaceHandle: Any)` abstract enough in `StreamPlayer` to swap `SurfaceView`/`AndroidExternalSurface` + `PixelCopy` if ever desired.

---

## 3. Section 3 — Alert Triggers, Scheduling & Notification Matching Architecture (R3)

### 3.1 Non-Intrusive Tapo Notification Monitoring

`TapoNotificationListenerService` extends `android.service.notification.NotificationListenerService` and obeys the **Strict Non-Intrusive Invariant**: it **NEVER** invokes `cancelNotification()`, `cancelAllNotifications()`, or `snoozeNotification()`. Tapo's status-bar notification remains completely untouched.

#### Filtering, Extraction & Normalization Pipeline

1. **Package Filter**: Accept only `sbn.packageName == prefs.tapoPackageName` (default `"com.tplink.iot"`).
2. **Noise & Stale-Rebind Filtering**:
   - Ignore `Notification.FLAG_ONGOING_EVENT` (`(sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0`) so persistent Tapo status/foreground notifications never trigger false wakes.
   - Ignore `Notification.FLAG_GROUP_SUMMARY` (`(sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0`) for trigger evaluation—while optionally logging it as `UNMATCHED_TAPO_NOTIFICATION` when the user enables `prefs.logIgnoredTapoSummaries` to diagnose Tapo app formatting changes.
   - **Stale Pre-Rebind Drop**: On `onListenerConnected()`, record `listenerConnectedWallTimeMs = clock.now().toEpochMilli()`. Discard any delivered notification with `sbn.postTime < listenerConnectedWallTimeMs - 5_000L` (preventing 3 AM false wakes from a 22:00 Tapo notification still sitting in the status bar after process restart or listener rebind).
3. **Field Extraction (Bounded)**: Extract from `sbn.notification.extras` (truncating each stored string to `512` chars and at most `10` lines for log safety):
   - `EXTRA_TITLE` (fallback `EXTRA_TITLE_BIG` / `EXTRA_CONVERSATION_TITLE`) -> `title`
   - `EXTRA_TEXT` -> `text`
   - `EXTRA_BIG_TEXT` -> `bigText`
   - `EXTRA_SUB_TEXT` (fallback `EXTRA_SUMMARY_TEXT`) -> `subText`
   - `EXTRA_TEXT_LINES` (InboxStyle `CharSequence[]`) -> `textLines`
   - Record `sbn.key` and `sbn.postTime`.
4. **Notification-Repost & Appended-Line Deduplication vs. Short Trigger Debounce**:
   - **Exact Repost Deduplication (LRUCache, capacity = 64)**: Compute `repostKey = "${sbn.key}|${sbn.postTime}|${sha256Hex(normalizedFields)}"`. If seen before, drop silently **without logging or re-triggering**.
   - **InboxStyle Appended-Line Deduplication (`sbn.key -> Set<normalizedLine>`)**: Tapo updates existing bundled notifications under the **same `sbn.key`** by appending new lines to `EXTRA_TEXT_LINES`. Tracking seen normalized lines per `sbn.key` (cleaned up on `onNotificationRemoved(sbn)` and LRU-capped) guarantees that appending `"Living Room: Motion"` never re-triggers an older `"Nursery: Baby Crying"` line still sitting in `EXTRA_TEXT_LINES`.
   - **Short Trigger Debounce (`triggerDebounceSeconds`, default `10 s`, bounded `1..60 s`)**: Maintained per `(cameraId, TriggerType.TAPO_BABY_CRY)` using `MonotonicClock` in `AlertCoordinator`. If a *new* notification arrives within `10 s` of the last accepted trigger for the same camera, log `SUPPRESSED_DEBOUNCE` without resetting audio/layout; once `> 10 s` elapses, a genuine subsequent baby cry **re-triggers and refreshes Android's screen idle timeout** (via `ON_AFTER_RELEASE`).
5. **Normalization, Multi-Camera Extraction & Collision-Safe Matching Rules**:
   - Normalize all extracted strings and configured rules by stripping invisible format characters (`Regex("[\\p{Cf}]")`, e.g., `\u200B`, `\u00AD`), then `Normalizer.normalize(input, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")`.
   - **Multi-Camera Bundle Support (`List<MatchedCamera>`)**: `TapoNotificationMatcher` returns **`List<MatchedCamera>`** (not a single match) so a bundled InboxStyle notification containing lines for two crying cameras (`["Nursery: Baby Crying", "Bedroom: Baby Crying"]`) emits triggers for **both** cameras rather than silently dropping the second baby.
   - **InboxStyle (`EXTRA_TEXT_LINES`) Cross-Line Isolation**: When `textLines` is non-empty, evaluate each **new** line independently first; pair `title`/`subText` as context *only* when `title` does not contain a keyword and the line does not already contain a camera name—never matching a camera name on line A with a keyword on line B. Only when `textLines` is empty does the matcher evaluate the flat joined `[title, text, bigText, subText]` corpus.
   - **Escaped Word-Boundary & Longest-Match-First Camera Priority**: Sort candidate `(camera, nameOrAlias)` pairs by descending normalized length and match using **`Regex.escape(normalizedName)`** inside non-alphanumeric word boundaries (`(?:^|[^\\p{L}\\p{N}])${Regex.escape(name)}(?:$|[^\\p{L}\\p{N}])`). Escaping prevents `PatternSyntaxException` crashes on camera names like `"Baby (Left)"` or `"Cam #1"`, while longest-match-first prevents `"Baby"` from matching `"Baby Room"` or `"Cam 1"` from colliding with `"Cam 10"`.
   - **Positive & Negative Keyword Matching**: Matches if any entry in `camera.tapoKeywords` (English defaults: `"baby crying"`, `"cry detected"`, configurable per camera for single words or localized strings) appears AND no entry in `camera.tapoNegativeKeywords` (defaults: `"not crying"`, `"stopped crying"`, `"crying detection"`) suppresses the phrase.
   - If keyword matches but no camera matches (or vice versa), log `UNMATCHED_TAPO_NOTIFICATION` with bounded raw fields so the user can inspect and 1-tap pick the exact text in the Alert Log.

---

### 3.2 ONVIF Motion Events (`PullPoint` Subscription)

`OnvifEventSubscriber` manages one coroutine supervisor per camera whenever `monitoringEnabled == true`, `camera.enabled == true`, `!camera.requiresPasswordReentry`, and **at least one enabled schedule** for that camera includes `TriggerType.ONVIF_MOTION`. Each camera exposes a live **PullPoint Health Status** (`Connected (last poll Xs ago)`, `Reconnecting`, `Unsupported`, `Auth/Clock Error`, `Paused`) in the Camera list & Setup UI so parents immediately spot silently dead motion monitoring before bedtime.

#### PullPoint Protocol Sequence

```text
OnvifEventSubscriber                           Camera ONVIF Event Endpoint (e.g. :2020/onvif/event_service)
        |                                                               |
        |-- CreatePullPointSubscription (InitialTerminationTime=PT2M) ->|
        |<-- SubAddr (raw wsa:To) + ServerCurrentTime / TerminationTime-|
        |     [grantedTtl = TerminationTime - CurrentTime]              |
        |     [anchorMs = monotonicClock.elapsedRealtimeMs()]           |
        |     [pullTimeout = clamp(grantedTtl / 3, 2s, 30s)]            |
        |                                                               |
        |   loop while active:                                          |
        |-- PullMessages (SOAP wsa:To=rawSubAddr, HTTP=cameraHost:Port, |
        |                 Timeout=pullTimeout, MessageLimit=32) ------->|
        |<-- PullMessagesResponse (NotificationMessage* items) ---------|
        |     [seed lastMotionState on PropertyOperation="Initialized"] |
        |     [dedup batch; rising-edge false->true + debounce -> emit] |
        |     [enforce >= 1_000 ms floor on empty/early-EOF responses]  |
        |                                                               |
        |   when elapsed >= max(grantedTtl/2, grantedTtl-pullTimeout-5s)|
        |-- Renew (SOAP wsa:To=rawSubAddr, TerminationTime=PT2M) ------>|
        |<-- RenewResponse (recompute grantedTtl & reset anchorMs) -----|
        |                                                               |
        |   on cancel / schedule disabled / service stop (best-effort): |
        |-- Unsubscribe (withTimeoutOrNull(1_500L), outside mutex) ---->|
```

#### SOAP Requirements, Clock-Skew-Immune Lease Timing & Topic/Payload Mapping

- **Clock-Skew-Immune Short-Lease Timing & Early-EOF Flood Protection**:
  - Request `InitialTerminationTime = PT2M` (reduces Tapo C200 ghost-subscription slot lockouts by 60% after crashes compared to `PT5M`).
  - Compute `grantedTtl = Duration.between(serverCurrentTime, serverTerminationTime)` directly from the camera's own XML response (fallback `60 s` if omitted/malformed), anchored strictly to `MonotonicClock.elapsedRealtimeMs()`.
  - Set `pullTimeout = (grantedTtl / 3).coerceIn(2.seconds, 30.seconds)` with OkHttp `readTimeout = pullTimeout + 10.seconds`. Run sequential `Renew` whenever `elapsed >= maxOf(grantedTtl / 2, grantedTtl - pullTimeout - 5.seconds)` (or recreate subscription immediately if `grantedTtl < 15.seconds`).
  - **Early-EOF / Empty-Response Flood Floor**: Tapo C200 firmware can close `PullMessages` immediately (`EOF` / empty batch) instead of blocking for `pullTimeout`. Enforce a mandatory **minimum `1_000 ms` inter-poll floor** (escalating to backoff on consecutive early EOFs) so the loop never DoS-floods Tapo's embedded HTTP daemon.
- **WS-Addressing & `SubscriptionReference` Host/Port Normalization**:
  - Keep the **verbatim `SubscriptionReference/Address` string** inside the SOAP `<wsa:To>` header (e.g., `http://127.0.0.1/onvif/event_service?Idx=0`).
  - Rewrite/normalize the **HTTP transport URL's host and port** to `(camera.host, camera.onvifPort)` (validated via `LocalSubnetValidator`) while preserving the subscription's path and query parameters.
  - Required `<wsa:Action>` values:
    - `http://www.onvif.org/ver10/events/wsdl/EventPortType/CreatePullPointSubscriptionRequest`
    - `http://www.onvif.org/ver10/events/wsdl/PullPointSubscription/PullMessagesRequest`
    - `http://www.onvif.org/ver10/events/wsdl/SubscriptionManager/RenewRequest`
    - `http://www.onvif.org/ver10/events/wsdl/SubscriptionManager/UnsubscribeRequest`
- **Namespace-Agnostic Motion Topic Suffix Matching**:
  - Strip arbitrary XML namespace prefixes per path segment (e.g., `tns1:`, `tt:`, `ns1:`) and match normalized local-name suffixes:
    - `VideoAnalytics/MotionDetection`
    - `RuleEngine/CellMotionDetector/Motion`
    - `CellMotionDetector/Motion` (prefix-less Tapo C200 firmware variant)
    - `RuleEngine/MotionRegionDetector/Motion`
    - `VideoSource/MotionAlarm`
- **Boolean Extraction & Rising-Edge Safety (Zero `Initialized` False Wakes)**:
  - Inspect `<tt:Data><tt:SimpleItem Name="..." Value="..."/></tt:Data>` for `Name="IsMotion"` OR `Name="State"`, trimming/lowercasing `"true"`/`"1"` -> `true` and `"false"`/`"0"` -> `false`. **Preserve prior `lastMotionState`** on missing/malformed `Value` (never reset to `false`, which would fabricate fake rising edges).
  - **`PropertyOperation="Initialized"` Rule**: On fresh subscription (boot, app restart, or Wi-Fi flap reconnect), cameras emit cached state with `PropertyOperation="Initialized"`. This MUST **only seed `lastMotionState = value` without emitting an alert**. Emit `TriggerType.ONVIF_MOTION` exclusively on `PropertyOperation="Changed"` (or omitted when prior known state was `false`) transitioning `false -> true`, collapsing duplicate events within each `MessageLimit = 32` batch and gating by `prefs.triggerDebounceSeconds` via `MonotonicClock`.
- **SOAP Fault Subcode Inspection, Non-Blocking `Unsubscribe` & Backoff**:
  - Parse SOAP Fault subcodes (`ter:ActionNotSupported`, `wsnt:UnacceptableTerminationTimeFault`, `wsa:DestinationUnreachable`, `ter:NoSuchResource`, `wsse:FailedAuthentication`) regardless of HTTP status (`400`, `404`, `500`), since Tapo wraps capability errors inside `HTTP 500`.
  - Keep `Unsubscribe` best-effort (`withTimeoutOrNull(1_500L)` outside the reconnect mutex) so a hanging camera never stalls Wi-Fi flap recovery.
  - On transient failures, reconnect with jittered exponential backoff (`2s -> 4s -> 8s -> 16s -> 32s -> 60s max`), immediately reset to `0s` whenever `ConnectivityManager.NetworkCallback` reports Wi-Fi regain. On `ActionNotSupported` or `WSPullPointSupport = false`, mark status `Unsupported` (*"ONVIF PullPoint unsupported; use Tapo Cry notifications"*) and pause retries until camera config changes.

---

### 3.3 Scheduling Engine (Start-Day Anchored Overnight & All-Day Windows)

Each camera supports `0..N` `CameraSchedule` records. There are **NO temporary snoozes** and **NO force-active overrides**—only `camera.enabled` and `schedule.enabled`. Day bitmasks strictly use ISO mapping `1 shl (dayOfWeek.value - 1)` (`MONDAY = 1 .. SUNDAY = 64`), never `java.util.Calendar`.

#### Exact Start-Day Anchored Evaluation Rules

Let `nowLocal = now.atZone(zoneId)` (reading current `zoneId` dynamically, never caching it), `today = nowLocal.toLocalDate()`, `todayDow = today.dayOfWeek`, `yesterdayDow = today.minusDays(1).dayOfWeek`, and `nowTime = nowLocal.toLocalTime()`:

1. **All-Day 24h Window (`isAllDay == true`)**:
   - Enables clean 24/7 newborn schedules without dropping `23:59:00–23:59:59` (static schedule rule, zero override semantics).
   - Active iff `todayDow in schedule.activeDays`.
2. **Same-Day Window (`!isAllDay && startTime < endTime`)**:
   - Active iff `todayDow in schedule.activeDays && nowTime >= startTime && nowTime < endTime`.
   - Example: `Mon 13:00 -> 15:00` (`activeDays = {MONDAY}`): active Monday `[13:00, 15:00)`.
3. **Overnight Window (`!isAllDay && startTime > endTime`)**:
   - `activeDays` anchors to the **start day** of the overnight sleep window.
   - Active iff `(todayDow in schedule.activeDays && nowTime >= startTime) || (yesterdayDow in schedule.activeDays && nowTime < endTime)`.
   - Example 1 (Weekday overnight): `activeDays = {MONDAY}`, `21:00 -> 07:00`:
     - Monday `22:30`: `today=MON in activeDays` & `22:30 >= 21:00` -> **ACTIVE**.
     - Tuesday `02:00`: `yesterday=MON in activeDays` & `02:00 < 07:00` -> **ACTIVE**.
     - Tuesday `07:00`: `07:00 < 07:00` is false -> **INACTIVE**.
   - Example 2 (Week wraparound): `activeDays = {SUNDAY}`, `21:00 -> 07:00`:
     - Monday `03:00`: `yesterday = today.minusDays(1).dayOfWeek == SUNDAY in activeDays` & `03:00 < 07:00` -> **ACTIVE**.
4. **Structural Validation (`startTime == endTime`, Empty Sets & Debounce Bound)**:
   - **UI & Import Validation**: Schedule editor and JSON import reject `!isAllDay && startTime == endTime` (*"Start and end times cannot be identical unless All-Day is enabled"*), `activeDays.isEmpty()`, and `triggers.isEmpty()`. Global `triggerDebounceSeconds` is bounded independently to `1..60 s` (default `10 s`).
   - **Evaluator Safeguard**: `ScheduleEvaluator` defensively treats `!schedule.isStructurallyValid()` as **always INACTIVE**.
5. **DST Transitions**:
   - Evaluating `today.minusDays(1).dayOfWeek` and `nowLocal.toLocalTime()` against `LocalTime` preserves wall-clock bedtime/wakeup alignment across spring-forward (`02:00 -> 03:00`) and fall-back (`02:00 -> 01:00`). (During fall-back repeated `01:00–01:59`, `nowTime < 07:00` stays continuously active; a same-day window placed wholly inside the skipped spring-forward hour such as `02:15 -> 02:45` has zero local occurrences on the spring-forward date and is explicitly documented and tested.)
6. **Overlapping Schedules Resolution**:
   - If multiple enabled schedules on the same camera match `(camera, triggerType, now)` simultaneously (e.g., Nap `12:00–15:00` overlapping Night `14:00–06:00`), their triggers effectively **union**—any matching schedule authorizes the wake-up, and `ScheduleEvaluator` deterministically records the first matching `scheduleId` (ordered by `id`) in `AlertLogEntity`.

#### Pure-JVM `ScheduleEvaluator` Reference Implementation (`:core:alerts`)

```kotlin
package com.babycam.core.alerts

import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraSchedule
import com.babycam.core.model.TriggerType
import java.time.Instant
import java.time.ZoneId

data class ScheduleEvaluationResult(
    val isEligible: Boolean,
    val matchingScheduleId: String? = null
)

class ScheduleEvaluator {

    fun isScheduleActiveAt(
        schedule: CameraSchedule,
        now: Instant,
        zoneId: ZoneId
    ): Boolean {
        if (!schedule.enabled) return false
        if (!schedule.isStructurallyValid()) return false

        val zoned = now.atZone(zoneId)
        val today = zoned.toLocalDate()
        val todayDow = today.dayOfWeek
        val yesterdayDow = today.minusDays(1).dayOfWeek
        val nowTime = zoned.toLocalTime()

        return when {
            schedule.isAllDay -> todayDow in schedule.activeDays
            schedule.startTime < schedule.endTime -> {
                todayDow in schedule.activeDays &&
                    !nowTime.isBefore(schedule.startTime) &&
                    nowTime.isBefore(schedule.endTime)
            }
            else -> {
                // Overnight window anchored to start day
                (todayDow in schedule.activeDays && !nowTime.isBefore(schedule.startTime)) ||
                    (yesterdayDow in schedule.activeDays && nowTime.isBefore(schedule.endTime))
            }
        }
    }

    fun evaluateForTrigger(
        camera: CameraConfig,
        schedules: List<CameraSchedule>,
        triggerType: TriggerType,
        now: Instant,
        zoneId: ZoneId
    ): ScheduleEvaluationResult {
        if (!camera.enabled) return ScheduleEvaluationResult(isEligible = false)

        val winner = schedules
            .filter { schedule ->
                schedule.cameraId == camera.id &&
                    triggerType in schedule.triggers &&
                    isScheduleActiveAt(schedule, now, zoneId)
            }
            .minByOrNull { it.id }
            ?: return ScheduleEvaluationResult(isEligible = false)

        return ScheduleEvaluationResult(
            isEligible = true,
            matchingScheduleId = winner.id
        )
    }
}
```

---

## 4. Section 4 — Wake-Up, Multi-Camera Alert, OS-Managed Screen Timeout & Audio Architecture (R4)

### 4.1 WakeAlertStateMachine Diagram & Transition Table

#### State Diagram (5 States — Android Manages Display Timeout Natively)

```text
                       USER_OPEN_MANUAL
        +---------------------------------------------+
        |                                             v
+---------------+   ALERT_ELIGIBLE (camA)     +------------------+
|IDLE_SCREEN_OFF| --------------------------> | ALERT_FULLSCREEN | <----+
+---------------+                             +--------+---------+      |
   ^  ^   ^  ^                                   |     |                |
   |  |   |  |   ALERT_ELIGIBLE (camB != camA)   |     | USER_TOGGLE_   | USER_TOGGLE_
   |  |   |  +-----------------------------------+     | LAYOUT         | LAYOUT
   |  |   |                                      v     v                |
   |  |   |   Android Screen Timeout /       +-------------------+      |
   |  |   |   SCREEN_OFF / ACTIVITY_ON_STOP  | ALERT_SPLIT_MULTI | -----+
   |  |   +--------------------------------- +-------------------+
   |  |
   |  |   ACTIVITY_ON_STOP / SCREEN_OFF      +----------------+   USER_ENTER_SETTINGS
   |  +------------------------------------- | SETTINGS_GUARD | <---------------------- (any state)
   |                                         +-------+--------+
   |                                                 | USER_EXIT_SETTINGS (returns to MANUAL_VIEWING
   |   Android Screen Timeout /                      v                     with NO retroactive hijack)
   |   SCREEN_OFF / ACTIVITY_ON_STOP         +----------------+
   +---------------------------------------- | MANUAL_VIEWING | (ALERT_ELIGIBLE camB -> split-screen
                                             +----------------+  + audio focus on camB)
```

#### Complete State & Transition Contract

> **OS-Managed Screen Sleep & Monotonic Identity**: `MonitorActivity` **never** sets `FLAG_KEEP_SCREEN_ON` and runs **zero** app-side wake countdowns. Android's system Display Screen Timeout turns off the display naturally when idle (and touching the screen or receiving a new alert via `ON_AFTER_RELEASE` resets Android's idle timer). `alertBadges: Map<String, Long>` (per-camera `lastAlertElapsedMs`, expiring after `300 s`) and `audioPriorityUntilElapsedMs` use `MonotonicClock.elapsedRealtimeMs()`. Every `MonitorActivity` instance holds a monotonic `activitySessionId: Long`; `ACTIVITY_ON_STOP(sessionId)` is **ignored** if `sessionId != activeSessionId`, preventing a finishing Activity's delayed `onStop()` from killing a brand-new concurrent alert.

| Current State | Event | Guard / Condition | Next State | Layout & Focus Side Effects | Window / OS Timeout / Audio Effects |
|---|---|---|---|---|---|
| `IDLE_SCREEN_OFF` | `ALERT_ELIGIBLE(camA, type)` | `camA` enabled + schedule active | `ALERT_FULLSCREEN` | `focusedCameraId = camA`; `alertBadges[camA] = nowMono` | `fullScreenIntent`-first BAL launch (no pre-wake `ACQUIRE_CAUSES_WAKEUP`); `isMuted = false`; `audioCam = camA`; Android's screen timeout manages sleep |
| `IDLE_SCREEN_OFF` | `USER_OPEN_MANUAL(camId?)` | User opens app icon (`enabledCameras.isNotEmpty()`) | `MANUAL_VIEWING` | Split if `camId == null && enabledCameras.size > 1`, else Fullscreen `camId ?: soleCam` | `isMuted = false`; in Split, `audioCam = prefs.defaultSplitAutoAudioCameraId` (if enabled) else first enabled camera; Android's screen timeout manages sleep |
| `IDLE_SCREEN_OFF` | `USER_OPEN_MANUAL` | `enabledCameras.isEmpty()` | `MANUAL_VIEWING` | `layout = LayoutMode.EMPTY` (prompt to Add Camera / Setup) | Zero streams |
| `IDLE_SCREEN_OFF` | `USER_ENTER_SETTINGS` | App launched into Setup Checklist or returning from external OS Settings | `SETTINGS_GUARD` | Show Settings / Setup Checklist UI | Zero streams |
| `ALERT_FULLSCREEN` | `ALERT_ELIGIBLE(camA, type)` | Same camera `camA` (past debounce) | `ALERT_FULLSCREEN` | Keep `camA` fullscreen; refresh `alertBadges[camA]` | Poke Android's screen timeout (`ON_AFTER_RELEASE`); `isMuted = false`; `audioCam = camA` |
| `ALERT_FULLSCREEN` | `ALERT_ELIGIBLE(camB, type)` | `camB != camA && enabledCameras.size > 1` | `ALERT_SPLIT_MULTI` | **Auto-switch to Split-Screen** (all enabled cams, alerting cams pinned first); `alertBadges[camB] = nowMono` | Poke Android's screen timeout (`ON_AFTER_RELEASE`); shift `audioCam = camB` & `isMuted = false` (subject to **Audio-Priority Dwell**: active `TAPO_BABY_CRY` within `30 s` is not overridden by `ONVIF_MOTION`) |
| `ALERT_FULLSCREEN` | `USER_TOGGLE_LAYOUT` | User taps Split button (`enabledCameras.size > 1`) | `ALERT_SPLIT_MULTI` | Switch to Split-Screen (all enabled cams) | Keep existing `audioCam` |
| `ALERT_SPLIT_MULTI` | `ALERT_ELIGIBLE(camX, type)` | Any enabled eligible camera `camX` | `ALERT_SPLIT_MULTI` | Stay Split-Screen; refresh `alertBadges[camX]` | Poke Android's screen timeout (`ON_AFTER_RELEASE`); shift `audioCam = camX` & `isMuted = false` (respecting `TAPO_BABY_CRY` 30 s priority dwell over `ONVIF_MOTION`) |
| `ALERT_SPLIT_MULTI` | `USER_TOGGLE_LAYOUT(camId)` | User taps Fullscreen on `camId` | `ALERT_FULLSCREEN` | Switch to Fullscreen `camId` | `audioCam = camId` |
| `MANUAL_VIEWING` | `USER_TOGGLE_LAYOUT(camId?)` | User taps Split (`camId == null && enabledCameras.size > 1`) or Fullscreen (`camId != null`) | `MANUAL_VIEWING` | Toggle Split <-> Fullscreen | `audioCam = camId ?: audioCam` |
| `MANUAL_VIEWING` | `ALERT_ELIGIBLE(cam, type)` | Same camera `cam` while already Fullscreen `cam` (or `enabledCameras.size <= 1`) | `MANUAL_VIEWING` | Stay Fullscreen `cam`; `alertBadges[cam] = nowMono` | Poke Android's screen timeout (`ON_AFTER_RELEASE`); **`audioCam = cam`; `isMuted = false`** |
| `MANUAL_VIEWING` | `ALERT_ELIGIBLE(cam, type)` | `(inSplit || focusedCameraId != cam) && enabledCameras.size > 1` | `MANUAL_VIEWING` | **Switch/stay Split-Screen** (all enabled cams); `alertBadges[cam] = nowMono` | Poke Android's screen timeout (`ON_AFTER_RELEASE`); shift `audioCam = cam` & `isMuted = false` (respecting cry priority dwell) |
| Any active state | `CAMERAS_CONFIG_CHANGED(enabledIds)` | Camera added/disabled/deleted or backup imported | Same state | Sanitize `focusedCameraId`, `activeAudioCameraId`, `alertBadges`, `qualityOverrides`; Split -> Fullscreen if `size == 1`, or `LayoutMode.EMPTY` if `size == 0` | Rebind `RtspStreamManager` cleanly without dangling IDs |
| `IDLE_SCREEN_OFF` / `ALERT_*` / `MANUAL_VIEWING` | `USER_ENTER_SETTINGS` | User opens Settings / Setup Checklist / Cameras / Schedules / Log Picker / Backup | `SETTINGS_GUARD` | Show Settings UI | Ordered teardown of all `StreamPlayer`s (freeing `MediaCodec` + Tapo RTSP slots) |
| `SETTINGS_GUARD` | `ALERT_ELIGIBLE(camX, type)` | Any alert arrives while editing settings (or during interactive external-OS-settings deep-link TTL) | `SETTINGS_GUARD` | **No navigation hijack / no wake** | Log Alert with `SUPPRESSED_SETTINGS_GUARD` |
| `SETTINGS_GUARD` | `USER_EXIT_SETTINGS` | User explicitly closes Settings | `MANUAL_VIEWING` | Return to live view (`MANUAL_VIEWING` or `LayoutMode.EMPTY`, no retroactive alert hijack) | Restart live streams |
| `SETTINGS_GUARD` | `ACTIVITY_ON_STOP(sessionId)` | `sessionId == activeSessionId && !isChangingConfigurations` | `IDLE_SCREEN_OFF` (or retains `SETTINGS_GUARD` only while interactive `awaitingExternalSettingsReturn` TTL <= 2 min is active) | Clear `SETTINGS_GUARD` if not in deep-link TTL; `onStart()` re-emits `USER_ENTER_SETTINGS` on return | Ensure all RTSP players & audio stopped; `SCREEN_OFF_DETECTED` **unconditionally** clears `awaitingExternalSettingsReturn` and enters `IDLE_SCREEN_OFF` |
| Any active state | `SCREEN_OFF_DETECTED` / `ACTIVITY_ON_STOP(sessionId)` | Android's screen timeout turns off display (`Display.STATE_ON -> != STATE_ON` on `DEFAULT_DISPLAY`), user presses Power/Home, or active session leaves foreground (`!isChangingConfigurations`) | `IDLE_SCREEN_OFF` | Clear transient UI state, `awaitingExternalSettingsReturn`, `alertBadges`, & `qualityOverrides` | Defense-in-depth ordered teardown: **immediate mute -> finalize `FragmentedMp4Muxer` <= 1500 ms `NonCancellable` -> `stopAndRelease` all RTSP players -> `finishAndRemoveTask()`** |

---

### 4.2 Wake-Up, Bring-to-Front, Manual Viewing & Settings Guard

- **Zero Brightness / Volume Interference & Zero Chime**:
  - `AlertCoordinator` and `BabyCamMonitorService` never adjust `SCREEN_BRIGHTNESS` or `AudioManager.setStreamVolume()`.
  - The wake notification channel (`babycam_wake_channel_v1`) is configured with `NotificationManager.IMPORTANCE_HIGH`, `setSound(null, null)`, `enableVibration(false)`, and `enableLights(false)`, ensuring **no extra alert sound/chime/LED flash** occurs—only the live camera stream audio once unmuted.
- **`MonitorActivity.onCreate()` Launch Disambiguation**:
  - **Recreation (`savedInstanceState != null` or FSM already in `ALERT_*` / `SETTINGS_GUARD`)**: Bind to existing `AlertCoordinator` FSM state; do **NOT** emit `USER_OPEN_MANUAL`.
  - **Alert Wake Launch (`intent.getBooleanExtra(EXTRA_FROM_ALERT_WAKE, false)`)**: Bind to existing FSM alert state and register the new monotonic `activitySessionId`.
  - **Manual Launcher Tap**: If 0 cameras or critical permissions missing -> navigate directly to Setup Checklist and emit `USER_ENTER_SETTINGS` (never starting streams); otherwise emit `USER_OPEN_MANUAL`.
- **`MANUAL_VIEWING` vs `ALERT_*`**:
  - Opening BabyCam manually enters `MANUAL_VIEWING` (Android's normal display timeout governs screen sleep). In Split-Screen, audio starts on `prefs.defaultSplitAutoAudioCameraId` (if enabled) or the first enabled camera (`isMuted = false`). If an alert occurs for another camera while manually watching one camera (or split-screen), BabyCam transitions to split-screen of all enabled cameras, focuses audio on the alerting camera (unmuted, respecting cry priority dwell), refreshes Android's screen timeout via `ON_AFTER_RELEASE`, and highlights its alert badge.
- **`SETTINGS_GUARD` Invariants & External OS Settings Deep-Link Protection**:
  - Entered whenever the user navigates to Settings, Setup Checklist, Camera Edit, Schedule Edit, Alert Log Text-Picker, or Config Backup (including directly from `IDLE_SCREEN_OFF`).
  - **Releases Streams**: Performs ordered teardown of all `StreamPlayer` instances (freeing hardware `MediaCodec` decoders and Tapo's 2–3 RTSP session slots).
  - Suppresses auto-wake / screen hijacking while recording incoming eligible alerts in `AlertLogEntity` with `SUPPRESSED_SETTINGS_GUARD`.
  - **Setup Checklist External Deep-Link Guard**: When a parent taps an external OS Settings deep-link from Setup Checklist (Notification Access, Overlay Permission, Battery Optimization, Developer Options, Display Timeout), BabyCam sets an interactive-only `awaitingExternalSettingsReturn` flag (bounded to a **2-minute monotonic TTL**) so an incoming motion/cry alert does not yank them out of Android Settings mid-setup. `SCREEN_OFF_DETECTED` (`Display.STATE_OFF` / `STATE_DOZE`) **unconditionally clears** both `awaitingExternalSettingsReturn` and `SETTINGS_GUARD`, transitioning to `IDLE_SCREEN_OFF` so overnight monitoring is never blocked if the user walks away. On returning to `MonitorActivity`, `onStart()` inspects the active Compose route and ensures `SETTINGS_GUARD` stays active via `IDLE_SCREEN_OFF -> SETTINGS_GUARD`.
  - Explicitly closing Settings returns to `MANUAL_VIEWING` cleanly without retroactively hijacking the screen for prior suppressed alerts.

---

### 4.3 Alerts While Already Awake (Same-Camera & Multi-Camera)

1. **Same-Camera Re-Alert**: If `camA` alerts again (past `prefs.triggerDebounceSeconds`) while already in `ALERT_FULLSCREEN` or `ALERT_SPLIT_MULTI`, BabyCam pokes Android's idle screen timeout via a brief `ON_AFTER_RELEASE` wake lock release, ensures `camA` is unmuted (`isMuted = false`), and refreshes `alertBadges[camA]`.
2. **Multi-Camera Alert & Audio-Priority Dwell**: If `camB` alerts while awake in `ALERT_FULLSCREEN`, `ALERT_SPLIT_MULTI`, or `MANUAL_VIEWING` (and not in `SETTINGS_GUARD`):
   - Layout switches to (or stays in) **Split-Screen showing all enabled cameras** (`1..N`), pinning alerting cameras to the top of scrollable `> 6` grids.
   - Audio focus shifts to `camB` (`activeAudioCameraId = camB`, unmuted) **unless** the currently focused camera had a `TAPO_BABY_CRY` within the last `30 s` and `camB`'s trigger is lower-priority `ONVIF_MOTION` (preventing a fluttering curtain from stealing audio away from a crying baby; manual speaker taps always override dwell immediately).
   - Alert badges appear on all alerting cameras (`camA`, `camB`) with per-camera monotonic expiry (`300 s`).
   - Android's native screen timeout is refreshed via `ON_AFTER_RELEASE`.

---

### 4.4 Android-Managed Screen Sleep & Activity Teardown

BabyCam deliberately builds **zero** custom sleep/keep-awake infrastructure:
- `MonitorActivity` **never** sets `FLAG_KEEP_SCREEN_ON`, has **no** app-level wake duration timer, and has **no** `Keep Awake` or `Sleep Now` buttons.
- After an alert wakes the phone and opens the triggering camera's live video stream, **Android's built-in Display Screen Timeout** (configured once in Android Display Settings, e.g., 1 min, 2 min, or 5 min—with Developer Options `"Stay awake while charging" = OFF`) naturally turns the screen off when idle, and any touch on the screen (or a new Tapo/ONVIF alert via `ON_AFTER_RELEASE`) naturally resets Android's timeout.
- **Strict Ordered Teardown on Screen-Off / Power Button / Home**:
  1. Immediately mute all players (`volume = 0f`) and disable audio tracks so zero sound leaks once the screen turns off.
  2. Finalize any active packet-teed `FragmentedMp4Muxer` recording gracefully into `MediaStore` on `ServiceScope` under `withContext(NonCancellable)` with a bounded `1_500 ms` flush timeout **before** releasing the underlying `StreamPlayer`.
  3. Stop and release every `StreamPlayer` instance (`stop()`, `release()`).
  4. Release any transient wake lock and call **`MonitorActivity.finishAndRemoveTask()`** (so the next Tapo notification wakes cleanly into a fresh `MonitorActivity.onCreate()` with `android:showWhenLocked="true"` and `android:turnScreenOn="true"`).
  5. `TapoNotificationListenerService`, `AlertCoordinator`, and `BabyCamMonitorService` remain alive in the background ready for the next scheduled alert.

---

### 4.5 Audio Architecture & Zero Background Audio Invariant

- **Single Source of Truth & Single-`AudioTrack` Execution**: `WakeAlertStateMachine` owns `activeAudioCameraId` and `isMuted`; `AudioFocusController` applies this onto `@Singleton RtspStreamManager` players on `Dispatchers.Main.immediate`, enabling `C.TRACK_TYPE_AUDIO` (`volume = 1.0f` if unmuted, `0.0f` if muted) ONLY on `activeAudioCameraId` (and keeping audio track enabled at `0.0f` only if another tile is actively recording MP4) while disabling `C.TRACK_TYPE_AUDIO` on all other split tiles.
- **Automatic Unmute on Alert Wake-Up**: Every alert wake-up or multi-camera alert sets `isMuted = false` without touching OS stream volume.
- **Quick Mute / Unmute Toggle**: Prominent 1-tap speaker mute button on both Full-Screen and Split-Screen HUDs (explicitly labeled as audio mute, never alert snooze).
- **Defense-in-Depth Zero Background Audio When Screen Is Off (Race-Free)**:
  1. **`MonitorActivity.onStop()` (Guarded Against Rotation & Session Races)**: Guarded by `if (!isChangingConfigurations)` so Portrait <-> Landscape rotation and Sunset `uiMode` dark-mode toggles never drop streams, while genuine backgrounding triggers the ordered teardown (`mute -> finalize recording -> stopAndRelease`) and emits `ACTIVITY_ON_STOP(activitySessionId)`.
  2. **Edge-Triggered `DisplayManager.DisplayListener` (`Display.DEFAULT_DISPLAY`) + `3 s` Wake Watchdog**: Registered in `BabyCamMonitorService` filtering strictly `displayId == Display.DEFAULT_DISPLAY`. Tracks `lastDisplayState` and emits `SCREEN_OFF_DETECTED` **only on transitions from `Display.STATE_ON` -> any state `!= Display.STATE_ON`** (`STATE_OFF`, `STATE_DOZE`, `STATE_DOZE_SUSPEND`, `STATE_OFF_SUSPEND`, `STATE_UNKNOWN`)—eliminating the 50–200 ms wake-up black-screen race where `MonitorActivity.onCreate()` runs before `STATE_ON` settles. Exposes `isDisplayOn: StateFlow<Boolean>` so `RtspStreamManager` streams whenever `isActivityStarted && isDisplayOn && state.shouldStream`, backed by a **`3 s` wake watchdog** that reverts to `IDLE_SCREEN_OFF` if `STATE_ON` never arrives.
  3. **`Intent.ACTION_SCREEN_OFF` BroadcastReceiver**: Registered dynamically in `BabyCamMonitorService` as a secondary OS signal triggering the same immediate ordered teardown.

---

## 5. Section 5 — Reliability, Utilities, Phased Roadmap & Verification Plan (R5)

### 5.1 Boot Auto-Start, Update Recovery & Service Resilience

- **`BootAndUpdateReceiver` (Zero-I/O `onReceive()`)**: Registered for `android.intent.action.BOOT_COMPLETED`, `android.intent.action.QUICKBOOT_POWERON`, and **`android.intent.action.MY_PACKAGE_REPLACED`** (so sideloading an updated APK via `adb install -r` or file manager immediately restarts monitoring instead of leaving it dead until manual launch). To avoid ANRs or `ForegroundServiceDidNotStartInTimeException`, `onReceive()` performs **zero blocking I/O** and calls `startForegroundService(monitorServiceIntent)` wrapped in `try/catch (ForegroundServiceStartNotAllowedException)`.
- **Strict 5-Second FGS Rule, Explicit `specialUse` Type & Async Preference Check**: `BabyCamMonitorService.onCreate()` / `onStartCommand()` immediately invokes:
  ```kotlin
  startForeground(
      NOTIFICATION_ID_MONITOR,
      persistentSilentNotification,
      ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
  )
  ```
  then checks `UserPreferences.monitoringEnabled` asynchronously in `ServiceScope`, calling `stopSelf()` cleanly if disabled.
- **Process-Death Resilience (`AlertCoordinator` + Foreground Service Self-Heal)**: Because `AlertCoordinator` lives in `ApplicationScope`, `TapoNotificationListenerService` alerts still evaluate schedules and wake `MonitorActivity` even if `BabyCamMonitorService` was killed (avoiding Android 15's restriction against background FGS starts from NLS). Whenever `MonitorActivity.onStart()` executes in foreground and `monitoringEnabled == true`, it safely calls `startForegroundService(BabyCamMonitorService)` to ensure ONVIF `PullPoint` supervisors are alive.
- **Instant Wi-Fi Recovery (`NetworkCallback`) & Listener Rebind**: `BabyCamMonitorService` registers a `ConnectivityManager.NetworkCallback` (`NetworkCapabilities.TRANSPORT_WIFI`) that immediately resets `OnvifEventSubscriber` and RTSP exponential backoff to `0 s` and drops stale half-open sockets whenever Wi-Fi connects/recovers after a boot delay or router reboot. Returns `START_STICKY` from `onStartCommand()`, and calls `NotificationListenerService.requestRebind(ComponentName(this, TapoNotificationListenerService::class.java))` on startup and from `TapoNotificationListenerService.onListenerDisconnected()` with bounded backoff (`2s..60s`).

---

### 5.2 In-App Recent Alert & Notification Log

- **Storage, Bounds & Throttled Retention**: `AlertLogEntity` stores up to `prefs.alertLogMaxEntries` (default `500`) entries or `prefs.alertLogRetentionDays` (default `30 days`). Pruning runs every `25` inserts (preventing flash write amplification during flapping alerts), and every stored raw notification field is capped at `512` chars (max `10` lines in `rawTextLinesJson`) to prevent unbounded DB growth or leaking verbose non-alert Tapo text. Includes a 1-tap **"Clear Alert Log"** button (with confirmation) and an opt-in **"Log ignored Tapo summaries"** diagnostic toggle.
- **Captured Fields**: Timestamp, `TriggerType` (`TAPO_BABY_CRY` / `ONVIF_MOTION`), matched `cameraId` & snapshot name, `scheduleId`, `AlertOutcome` (`WOKE_SCREEN`, `REFRESHED_WAKE_FULLSCREEN`, `REFRESHED_WAKE_SPLIT`, `SWITCHED_MULTI_CAMERA_SPLIT`, `MANUAL_MODE_ALERT_FOCUS`, `SUPPRESSED_SETTINGS_GUARD`, `SUPPRESSED_SCHEDULE_INACTIVE`, `SUPPRESSED_CAMERA_DISABLED`, `SUPPRESSED_DEBOUNCE`, `UNMATCHED_TAPO_NOTIFICATION`), `reasonDetail`, and bounded raw Tapo fields (`rawTitle`, `rawText`, `rawBigText`, `rawSubText`, `rawTextLinesJson`).
- **1-Tap Text Picker UI with Live Match Preview**:
  - Tapping any Tapo entry opens a detail sheet showing each extracted field (`Title`, `Text`, `BigText`, `SubText`, parsed `TextLines`) as selectable chips/lines.
  - User taps a chip/substring -> chooses **"Use as Camera Tapo Name"**, **"Add as Camera Alias"**, or **"Add to Keyword Filter"** for a chosen camera. Shows a **live historical-match preview** (warning if a picked keyword is overly generic like `"Tapo"` or `"detected"` and would match non-cry alerts in recent history). Entering the picker activates `SETTINGS_GUARD` so live tuning never gets interrupted by wakeups.

---

### 5.3 JSON Config Export / Import (`schemaVersion = 1`)

- **Credential Export Policy & Crypto Spec**:
  - **Default Export (Redacted)**: `credentialMode = "REDACTED"`, passwords omitted (`ciphertextBase64 = null`). Export UI shows a clear privacy notice that LAN IPs, usernames, RTSP paths, and camera names remain plaintext in the JSON file. On import to a new device, UI prompts the user in a single checklist to enter passwords for newly imported cameras.
  - **Optional Passphrase-Encrypted Export**: User explicitly checks *"Include encrypted passwords"* and enters a non-empty export passphrase. Passwords are serialized as UTF-8 JSON `{ "<cameraId>": "<plainPassword>", ... }` and encrypted strictly using **`PBKDF2WithHmacSHA256`** (`310_000` iterations, 16-byte random salt; benchmarked on target ARM device) -> 256-bit AES key -> **`AES/GCM/NoPadding`** (`12`-byte random IV, `128`-bit tag) with **`"$schemaVersion|$exportedAtIso|$mode|$kdf|$iterations|$saltBase64"` bound as GCM AAD** so header tampering or ciphertext swapping fails authentication.
- **Transport, Hardened Validation & Merge/Replace Semantics**: Uses Storage Access Framework (`ActivityResultContracts.CreateDocument("application/json")` and `OpenDocument`) with a hard **`<= 2 MB` input size cap** and `ignoreUnknownKeys = false` for `schemaVersion == 1`. On import:
  1. Validates `schemaVersion == 1`, unique `camera.id` and `schedule.id`, `onvifPort in 1..65535`, `LocalSubnetValidator` (E1 LAN-only hosts/URIs), non-blank `tapoKeywords`, structural schedule rules (`isAllDay || startTime != endTime`, `activeDays.isNotEmpty()`, `triggers.isNotEmpty()`), `triggerDebounceSeconds in 1..60`, and referential integrity of `defaultSplitAutoAudioCameraId` (clearing if missing).
  2. Decrypts & validates `credentialBlock` **in memory before touching Room**, and detects `(host, onvifPort)` collisions in Merge mode (preventing duplicate Tapo cameras that double RTSP/PullPoint load).
  3. Shows a **Preview Summary** (cameras count, schedules count, detected collisions, and explicit **Merge** vs **Replace** choice).
  4. Executes Room updates atomically inside `database.withTransaction { ... }`, then updates `DataStore` only on Room commit success:
     - **Merge Mode**: Upserts `CameraEntity` & `CameraScheduleEntity` by ID (updating existing `(host, onvifPort)` rows if matched); because passwords live in the separate `camera_credentials` table, `REDACTED` upserts **never overwrite existing passwords** and flag only cameras without a `camera_credentials` row for password entry.
     - **Replace Mode**: Deletes removed `CameraEntity` rows (which **automatically purges orphaned rows in `camera_credentials` via `ON DELETE CASCADE`**), inserts imported rows, and writes decrypted credentials (or sets `requiresPasswordReentry = true` if `REDACTED`).

#### JSON Backup Schema (`schemaVersion = 1`)

```json
{
  "schemaVersion": 1,
  "exportedAtIso": "2026-12-30T15:30:00Z",
  "appPreferences": {
    "monitoringEnabled": true,
    "tapoPackageName": "com.tplink.iot",
    "triggerDebounceSeconds": 10,
    "holdCpuWakeLockWhileMonitoring": false,
    "defaultSplitAutoAudioCameraId": null,
    "alertLogMaxEntries": 500,
    "alertLogRetentionDays": 30,
    "logIgnoredTapoSummaries": false
  },
  "credentialBlock": {
    "mode": "REDACTED",
    "kdf": null,
    "saltBase64": null,
    "iterations": null,
    "ivBase64": null,
    "ciphertextBase64": null
  },
  "cameras": [
    {
      "id": "cam-nursery-01",
      "displayName": "Nursery Crib",
      "enabled": true,
      "host": "192.168.1.50",
      "onvifPort": 2020,
      "username": "cam_local",
      "mainStreamUri": "rtsp://192.168.1.50:554/stream1",
      "subStreamUri": "rtsp://192.168.1.50:554/stream2",
      "mainProfileToken": "profile_1",
      "subProfileToken": "profile_2",
      "ptzSupported": true,
      "ptzProfileToken": "profile_1",
      "onvifMotionSupported": true,
      "tapoCameraName": "Nursery",
      "tapoAliases": ["Crib Cam"],
      "tapoKeywords": ["baby crying", "cry detected"],
      "tapoNegativeKeywords": ["not crying", "stopped crying", "crying detection"],
      "sortOrder": 0,
      "schedules": [
        {
          "id": "sched-night-01",
          "name": "Weeknight Sleep",
          "enabled": true,
          "activeDays": ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY"],
          "startTime": "20:30",
          "endTime": "07:00",
          "isAllDay": false,
          "triggers": ["TAPO_BABY_CRY", "ONVIF_MOTION"]
        }
      ]
    }
  ]
}
```

---

### 5.4 Manual Snapshot & Non-Disruptive Packet-Teed MP4 Recording

#### Deterministic Filenames, Storage Guards & Orphan Cleanup
- Filenames follow `BabyCam_<SanitizedCameraName>_yyyyMMdd_HHmmss.jpg` (`Pictures/BabyCam`) and `.mp4` (`Movies/BabyCam`).
- Before starting capture, check free space via `StatFs` (abort with toast if `< 100 MB` free) and enforce a max recording cap (`30 min` or `1 GB` per clip).
- On app/service startup, sweep and delete any BabyCam-owned `MediaStore` rows stuck with `IS_PENDING = 1` older than `5 minutes` left behind by unexpected process crashes.

#### Manual Snapshot
- Captures the currently rendered video frame from the active camera's `TextureView` at **native video resolution** via `textureView.getBitmap(videoWidth.coerceAtMost(1920), videoHeight.coerceAtMost(1080))` (guarded by `textureView.isAvailable && bitmap != null`, or `PixelCopy` on a dedicated `HandlerThread`), encodes to JPEG (quality `95`) on `Dispatchers.IO`, and inserts into `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` (`RELATIVE_PATH = "Pictures/BabyCam"`, `IS_PENDING = 1 -> 0`).

#### Non-Disruptive Packet-Teed Fragmented MP4 Recording (`media3-muxer`)
- **Why Packet-Teeing Is Mandatory**: Tapo C200/C210/C225 cameras strictly limit concurrent RTSP sessions to **2–3 streams**. Opening a second RTSP connection solely for recording would fail or kick off live playback.
- **Why `FragmentedMp4Muxer` + Off-Thread `Channel` Replaces Platform `MediaMuxer`**:
  1. `Media3StreamPlayer` wraps `RtspMediaSource` inside a custom `CompositeMediaSource<Void>` (`RecordingTeeMediaSource`) whose `MediaPeriod` wraps `selectTracks()` -> `SampleStream.readData(formatHolder, buffer, readFlags)`.
  2. **Safe `SampleStream.readData()` Protocol**: The tee **strictly ignores** calls where `(readFlags and (SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA)) != 0` or `result != C.RESULT_BUFFER_READ`. Because ExoPlayer leaves `DecoderInputBuffer.data` unflipped (`position == sampleEnd`, `limit == capacity`), the tee copies **`0 until buffer.data.position()`** into a pooled byte array and pushes it via `trySend()` into a **bounded `Channel`** drained on `Dispatchers.IO`—**never running disk I/O or audio encoding on ExoPlayer's `InternalPlaybackThread`** (if the channel fills, drop recording samples with a warning rather than stalling live video).
  3. **Annex-B -> AVCC Conversion & Crash Resilience**: Uses **`androidx.media3:media3-muxer`'s `FragmentedMp4Muxer`** with `AnnexBToAvccConverter.DEFAULT` writing directly to a `RecordingSink` (`ParcelFileDescriptor` / `FileChannel` from `MediaStore` `Movies/BabyCam`, `IS_PENDING = 1`—no double-storage copy). `FragmentedMp4Muxer` converts `RtspMediaSource`'s Annex-B H.264/H.265 NALUs (`00 00 00 01`) cleanly to AVCC and writes periodic `moof`/`mdat` fragments so even a sudden power loss leaves a playable MP4!
  4. **Keyframe Alignment, PTS Rebasing & Monotonicity**: UI displays *"Waiting for keyframe..."* until the first video IDR keyframe (`C.BUFFER_FLAG_KEY_FRAME`) arrives; all pre-keyframe audio/video samples are dropped. Record `firstVideoKeyframeTimeUs` and rebase all video/audio timestamps (`ptsUs = (rawTimeUs - firstVideoKeyframeTimeUs).coerceAtLeast(lastTrackPtsUs + 1)`) so RTCP SR sync jumps never trigger muxer `IllegalStateException`. If stopped before any keyframe arrives, abort via `RecordingSink.abortAndDelete()` (deleting the pending `MediaStore` row cleanly).
  5. **Audio Handling in MP4**: Compressed AAC (`audio/mp4a-latm`) passes directly to `FragmentedMp4Muxer`. For G.711 PCMU/PCMA, the `Dispatchers.IO` recorder coroutine decodes G.711 -> 16-bit PCM -> AAC via `MediaCodec` (`audio/mp4a-latm`, resampling `8 kHz -> 16 kHz` or selecting `c2.android.aac.encoder` if the device's hardware AAC encoder rejects `8000 Hz` mono, and draining EOS cleanly before `close()`), falling back to video-only MP4 with a UI notice if AAC encoder init fails.
  6. **Tier Lock & Ordered `NonCancellable` Finalization**: While `isRecording == true` on camera `X`, `RtspStreamManager` locks `X`'s stream tier (`SD_SUB` or `HD_MAIN`) across Split <-> Full-Screen transitions so mid-stream resolution/SPS/PPS changes never corrupt the MP4. When Android turns the screen off or the user leaves the app (`SCREEN_OFF_DETECTED` / `ACTIVITY_ON_STOP`), `MediaCaptureManager.stopRecording()` runs inside `ServiceScope` under `withContext(NonCancellable)` with a `1_500 ms` drain timeout **before** `StreamPlayer.stopAndRelease()`.

---

### 5.5 Phased Implementation Roadmap

| Phase | Modules Touched | Deliverables & Implementation Focus | Exit Gate |
|---|---|---|---|
| **Phase 0: Tapo C200 Hardware Protocol Spike** | Docs / Fixtures | Capture real Tapo C200 RTSP `DESCRIBE` SDP (`m=application/TP-Link`, `PCMU/8000` PT), ONVIF `GetCapabilities`/`GetConfigurationOptions`/`PullPoint`/`PTZ` XML traces (cross-checked against `sproctor/ONVIF-Camera-Kotlin` and `python-onvif-zeep-async` references), and real Tapo `StatusBarNotification` `Bundle` dumps; verify Media3 `>= 1.5.1` + built-in `c2.android.g711.*` + special-char RTSP Digest auth | Real hardware traces checked in as sanitized test fixtures; zero protocol surprises before coding |
| **Phase 1: Foundation & Pure-JVM Core** | `:core:model`, `:core:alerts`, `:core:data` | Domain models (`MonotonicClock`, `isAllDay`, `RecordingSink`), `ScheduleEvaluator`, `TapoNotificationMatcher` (`List<MatchedCamera>`, `Regex.escape`, `\p{Cf}`), `WakeAlertStateMachine` (`activitySessionId`, cry dwell), Room DB (`camera_credentials` table) + Keystore corruption recovery + DataStore + hardened JSON backup (`PBKDF2` + GCM AAD) | 100% pure-JVM + Robolectric tests passing for schedule overnight/all-day/DST, FSM transitions, Tapo matcher, Room/Keystore/JSON |
| **Phase 2: ONVIF Networking** | `:core:onvif` | `LocalSubnetValidator`, `OnvifDiscoveryClient` (fixed `e:mustUnderstand`, ephemeral port `0`, `>= 16 KB` buffer), `OnvifMediaPtzClient` (clock-skew persist/resync, custom RFC 2617/7616 `DigestAuthenticator`, `GetConfigurationOptions`, non-flooding PTZ + `Call.cancel()` + 3× `Stop` retry), `OnvifEventSubscriber` (`PT2M`, `Initialized` seed-only, `1 s` EOF floor, SOAP Fault subcodes, UI health) | MockWebServer SOAP & mock UDP WS-Discovery integration tests passing |
| **Phase 3: Streaming, Audio & Capture** | `:core:streaming` | `StreamPlayer` / `Media3StreamPlayer` (Media3 `>= 1.5.1`, valid `DefaultLoadControl(500, 1500, 200, 400)`, SDP sanitizer, built-in G.711 + pure-Kotlin fallback renderer, `TEARDOWN`-before-`SETUP` tier switch, `setEnableDecoderFallback(true)` + SW fallback, `5 s` frozen-frame watchdog), single-`AudioTrack` `AudioFocusController`, `MediaCaptureManager` (`getBitmap(w,h)` + `FragmentedMp4Muxer` + orphan cleanup) | Scripted Tapo-quirk mock RTSP + `MediaMTX` multi-stream (>2 cams) integration tests + `MediaExtractor` MP4 verification passing |
| **Phase 4: Services & Platform Lifecycle** | `:app` | `@Singleton AlertCoordinator` (`ApplicationScope` `Channel`), `BabyCamMonitorService` (`specialUse` FGS, `WifiLock`, `NetworkCallback`, edge-triggered `DisplayMonitor` on `DEFAULT_DISPLAY` + `3 s` wake watchdog, `ACTION_SCREEN_OFF`), `TapoNotificationListenerService` (read-only, stale-rebind drop, InboxStyle seen-lines), `BootAndUpdateReceiver` (`BOOT_COMPLETED` + `MY_PACKAGE_REPLACED`), `fullScreenIntent`-first BAL launcher (Android 15 creator BAL mode) | Robolectric service/receiver/NLS-spy tests + zero-audio screen-off & FGS-death resilience tests passing |
| **Phase 5: Jetpack Compose UI** | `:app` | `MonitorActivity` (manifest `showWhenLocked`/`turnScreenOn`, `enableEdgeToEdge()` + `WindowInsets`, `uiMode|keyboardHidden`, zero `FLAG_KEEP_SCREEN_ON`, `finishAndRemoveTask()` on screen-off), Full-Screen (collapsible PTZ + Camera Cards) & Split adaptive grid (>6 alert pinning & off-screen detach), PTZ D-pad/joystick (`pointerId` + `onWindowFocusChanged(false)`), Settings Guard + external-settings deep-link TTL, Setup Checklist (incl. DND + `"Stay awake" = OFF` + Display Timeout shortcut + Keystore banner), Alert Log + Clear Log + 1-tap picker with live preview, JSON SAF UI | Compose UI test suite passing in Portrait & Landscape |
| **Phase 6: Device Validation & Soak Hardening** | All | End-to-end testing on LineageOS 22.1+ / Android 15 (API 35) device & emulator: edge-to-edge insets, BAL wake from screen off without pre-wake WakeLock, multi-camera alerts, `adb install -r` update recovery, Doze idle, Wi-Fi router reboot, brightness/volume invariance, `dumpsys media.audio_flinger`, 24 h FD/memory/WakeLock soak test | All automated suites + device & soak checklist green; release/sideload APK built |

---

### 5.6 Verification, Simulation & Device Test Strategy

#### 1. Build, Static Analysis & Unit Tests (No Hardware Required)

```bash
# Build debug APK & validate manifest/resources/Gradle graph
./gradlew assembleDebug

# Android Lint (checks FGS types, edge-to-edge, allowBackup=false, exported, WakeLock flags)
./gradlew lintDebug

# Pure-JVM + Robolectric unit tests across all modules
./gradlew testDebugUnitTest
```

**Required Unit Test Suites**:
- **`:core:alerts` (`ScheduleEvaluatorTest`)**: Same-day windows, `isAllDay` 24/7 windows, overnight windows (`Mon 21:00 -> Tue 07:00` at `Tue 02:00` and `Tue 07:00`), week wraparound (`Sun 21:00 -> Mon 07:00`), ISO day bitmask `1 shl (dayOfWeek.value - 1)`, `!isAllDay && startTime == endTime` / empty `activeDays` / empty `triggers` rejection & inactivity, DST spring-forward (including vanished `02:15 -> 02:45` window) and fall-back, and overlapping schedules unioning triggers deterministically.
- **`:core:alerts` (`TapoNotificationMatcherTest`)**: NFKC + `[\p{Cf}]` zero-width stripping, `Regex.escape` camera names with metacharacters (`"Baby (Left)"`, `"Cam #1"`), multi-camera InboxStyle bundles (`List<MatchedCamera>`), `sbn.key -> Set<normalizedLine>` appended-line dedup (preventing re-trigger of old cry lines), cross-line isolation, longest-match-first word-boundary matching (`"Baby"` vs `"Baby Room"`), negative keyword suppression (`"not crying"`, `"stopped crying"`), stale pre-rebind notification discard, group summary/ongoing ignore + opt-in debug logging, SHA-256 repost dedup vs monotonic debounce.
- **`:core:alerts` (`WakeAlertStateMachineTest` — JUnit 5 + Turbine)**: Every row in Section 4.1—`IDLE_SCREEN_OFF -> ALERT_FULLSCREEN`, `ON_AFTER_RELEASE` refresh on repeat alerts, `IDLE_SCREEN_OFF -> SETTINGS_GUARD` direct transition, interactive external-settings deep-link TTL cleared unconditionally on `SCREEN_OFF_DETECTED`, `LayoutMode.EMPTY` (0 cameras), `CAMERAS_CONFIG_CHANGED` dangling-ID sanitization, `activitySessionId` ignoring delayed `onStop()` from a finishing Activity during a new alert, `TAPO_BABY_CRY` 30 s audio-priority dwell over `ONVIF_MOTION`, expiring `alertBadges`, `defaultSplitAutoAudioCameraId` in `MANUAL_VIEWING`, ordered recording-before-player teardown on `SCREEN_OFF_DETECTED`, and `3 s` wake watchdog.
- **`:core:data`**: Keystore AES-GCM round-trip + `CredentialReadResult.Corrupted` recovery, dedicated `camera_credentials` FK `ON DELETE CASCADE`, throttled Alert Log pruning + 512-char cap + Clear Log, JSON `schemaVersion = 1` export/import (`PBKDF2WithHmacSHA256` `310_000` + GCM AAD tamper rejection, `> 2 MB` rejection, `(host, onvifPort)` Merge collision dedup, `LocalSubnetValidator` WAN rejection, `REDACTED` Merge preserving `camera_credentials`, Replace cascading deletes, atomic rollback on malformed JSON).

#### 2. Simulated Integration Tests (Automated Fixtures, No Physical Cameras Required)

- **Mock ONVIF HTTP Server (`MockWebServer` / Ktor)**: Serves `GetSystemDateAndTime` (10-min clock skew + `LocalDateTime`/TZ fallback + simulated RTC reset -> `HTTP 401` auto-resync), WS-Security `PasswordDigest`/`Base64Binary` attribute validation, custom RFC 2617/7616 HTTP Digest (`qop=auth`, `stale=true`, wrong-password loop break), `GetCapabilities`/`GetServices` (`trt`/`tr2`), `GetProfiles`, `GetStreamUri`, `GetConfigurationOptions`, XXE/DTD & `> 256 KB` payload rejection, non-LAN redirect SSRF block, PTZ non-flooding `ContinuousMove` + `<tptz:Timeout>` fault fallback + `Call.cancel()` preemption + 3× `Stop` retry (verifying zero preset/patrol RPCs), and `PullPoint` (`PT2M` lease, `127.0.0.1` `SubscriptionReference` rewrite, `PropertyOperation="Initialized"` seeding with zero alert, prefix-less `CellMotionDetector/Motion` & `VideoSource/MotionAlarm` topics, malformed boolean preserving state, early-EOF `1_000 ms` floor, `HTTP 500` SOAP Fault subcode parsing, hanging `Unsubscribe` timeout isolation).
- **Mock UDP WS-Discovery Responder**: Verifies `e:mustUnderstand="true"`, ephemeral port `0` binding, `> 4096 B` `ProbeMatches` payload parsing, mixed `127.0.0.1`/IPv6/WAN `XAddrs` filtering, malformed datagram resilience, and `MulticastLock` release on `CancellationException`.
- **Scripted Tapo-Quirk Mock RTSP Server + `MediaMTX`**:
  - **Tapo-Quirk Mock RTSP Server**: Emits Tapo's exact `m=application/TP-Link 0 RTP/AVP smart/1/90000` SDP + `PCMU/8000`, enforces `maxSessions = 2` (verifying `TEARDOWN`-before-`SETUP` on `SD <-> HD` switch and `401` slot-exhaustion backoff), tests special-char Digest credentials (`@ : / # % + space`), verifies `DefaultLoadControl(500, 1500, 200, 400)` builds without `IllegalArgumentException`, and verifies `5 s` frozen-frame stall detection.
  - **Local `MediaMTX` + `ffmpeg` Fixture**: Serves 4 concurrent RTSP TCP streams (2× HD, 2× SD, G.711 PCMU + AAC) verifying >2 camera playback, single-`AudioTrack` track disabling on non-focused tiles, H.264/H.265 `setEnableDecoderFallback(true)` + SW fallback, tier-lock during active recording, `FragmentedMp4Muxer` + `AnnexBToAvccConverter` output integrity (`MediaExtractor` verification, `FLAG_PEEK` non-duplication, PTS monotonicity), and 0-frame abort deleting pending `MediaStore` row.
- **Synthetic `NotificationListenerService` Spy Fixture**: Subclasses/spies `NotificationListenerService` and throws `AssertionError` on **any** call to `cancelNotification*`, `snoozeNotification`, `clearNotificationEffects`, or `setNotificationPolicy` (since `ShadowNotificationManager` cannot detect NLS cancellations); verifies `onListenerDisconnected()` backoff `requestRebind()` and `@Singleton AlertCoordinator` handling alerts even when `BabyCamMonitorService` is stopped.
- **Service & Lifecycle Tests**: Verifies `BootAndUpdateReceiver` (`BOOT_COMPLETED` + `MY_PACKAGE_REPLACED`, zero blocking I/O), `startForeground` with `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`, Android 15 creator `ActivityOptions` BAL mode, `fullScreenIntent`-first ordering (confirming `ACQUIRE_CAUSES_WAKEUP` is NOT acquired before posting `fullScreenIntent`), `NetworkCallback` backoff reset, and `uiMode`/orientation `isChangingConfigurations` stream continuity.

#### 3. UI & Device/Emulator Instrumentation Tests (Android 15+ / API 35+)

```bash
# Run Compose UI & Instrumentation tests on connected Android 15 device or API 35 emulator
./gradlew connectedDebugAndroidTest
```

- **Compose UI Tests**: 3-camera & 7-camera (alert-pinned scrollable) split-screen grid in Portrait & Landscape, 1-tap Split <-> Fullscreen toggle, collapsible PTZ button & tappable Camera Quick-Switch Cards, HD/SD manual override + recording tier-lock indicator, PTZ D-pad/joystick press/release/`onWindowFocusChanged(false)` stop, edge-to-edge `WindowInsets` clearance, Alert Log + Clear Log + 1-tap text picker preview, Settings Guard & PullPoint health status badges.
- **End-to-End Device / Emulator Verification (`adb`)**:
  1. **BAL & Screen-Off Wake (Non-Spoofable Test Injection)**: Because `adb shell cmd notification post` posts under `com.android.shell` rather than `com.tplink.iot`, debug/instrumentation builds support either temporarily configuring `tapoPackageName = "com.android.shell"` in test prefs or using a debug-only local test broadcast into `AlertCoordinator`. Turn screen off (`adb shell input keyevent KEYCODE_SLEEP`), fire simulated alert -> verify `MonitorActivity` wakes display via `fullScreenIntent`, comes to top without PIN/pattern, shows alerting camera fullscreen, unmutes audio, leaves Tapo's notification untouched in `adb shell dumpsys notification --noredact`, and leaves `Settings.System.SCREEN_BRIGHTNESS` and `AudioManager.getStreamVolume(STREAM_MUSIC)` bit-for-bit identical before and after wake.
  2. **Zero Background Audio Check**: Wait for Android's screen timeout (or trigger `KEYCODE_SLEEP`), then run `adb shell dumpsys media.audio_flinger` -> verify **zero active audio playback tracks** for BabyCam package while `BabyCamMonitorService` remains running (`adb shell dumpsys activity services BabyCamMonitorService`).
  3. **Android-Managed Idle Sleep**: With Developer Options `"Stay awake" = OFF` and a short system `screen_off_timeout` (e.g., `15 s`), verify `FLAG_KEEP_SCREEN_ON` is never set on `MonitorActivity` (`adb shell dumpsys window windows`), Android turns off the display naturally on idle, and `MonitorActivity` finishes (`finishAndRemoveTask()`) so a subsequent Tapo alert wakes cleanly.
  4. **Boot, Sideload Update, Doze & Wi-Fi Flap Recovery**: Verify `adb reboot` (`BOOT_COMPLETED`), `adb install -r` (`MY_PACKAGE_REPLACED`), `adb shell dumpsys deviceidle force-idle` (Doze wakeup latency), Wi-Fi toggle/router reboot (`NetworkCallback` immediate reconnect), and Android 15 (LineageOS 22.1+) physical device verification.
  5. **24-Hour Soak Check**: Monitor `/proc/<pid>/fd` (socket/FD stability), `adb shell dumpsys meminfo` (no heap/native growth), and `adb shell dumpsys power` (zero leaked WakeLocks/WifiLocks) across overnight simulated cry/motion wake cycles.

---

## 6. Section 6 — Interactive UI Mockups & Screen Specifications (Mark 1 → Mark 3)

All BabyCam user interfaces live inside the single-activity Compose shell (`MonitorActivity`, `singleTask`, `android:showWhenLocked="true"`, `android:turnScreenOn="true"`, `configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden"`), organized into **8 reviewable screens / modal flows** plus the simulated `IDLE_SCREEN_OFF` natural-timeout sleep state.

### 6.1 Iteration Registry

| Iteration | Status | Interactive Mockup File | Notes |
|---|---|---|---|
| **Mark 1** | Superseded | [`mockups/mark-1/index.html`](mockups/mark-1/index.html) | Initial 8-screen interactive baseline (Android-managed screen sleep, always-visible PTZ pad, Quick Switch chips). |
| **Mark 2** | Superseded | [`mockups/mark-2/index.html`](mockups/mark-2/index.html) | **Screen 1 updated**: Collapsible `🕹 PTZ` button + tappable Camera Quick-Switch Cards; updated to `minSdk = 35` (Android 15). |
| **Mark 3** | **Current — Material 3 Compose Previews + HTML** | [`mockups/mark-3/index.html`](mockups/mark-3/index.html) & `app/src/main/java/com/babycam/ui/mockups/` | **Pixel 3 (`blueline`, `393×786 dp`) & Material 3 UX Overhaul**: Full **Material 3** (`androidx.compose.material3`) Compose `@Preview` mockups for all 8 screens (renderable via `android-cli` Compose Preview), plain-English labels, tappable **`ⓘ` info tooltips** (`ModalBottomSheet`), collapsible **Advanced** drawers on Screens 5 & 8, deduplicated Setup Checklist + conditional Keystore banner + Pixel 3 charger tip, and the compact **7-Day × 24h Weekly Schedule Coverage Strip** on Screen 6. |

#### 6.1.1 Material 3 Design System & Pixel 3 OLED Theming

All UI screens are implemented strictly with **Material Design 3 (`androidx.compose.material3`)**:
- **Color Scheme & OLED Night-Friendliness**: Uses `MaterialTheme` with **Material 3 Dark Color Scheme** by default (deep charcoal/OLED-friendly surfaces that minimize glare at 3 AM and protect Pixel 3's LG POLED panel), supporting Android 15 **Dynamic Color (`dynamicDarkColorScheme` / `dynamicLightColorScheme`)** on device with a curated calm-nursery blue/teal/amber fallback palette for `@Preview` determinism.
- **Material 3 Component Mapping**:
  - **Top chrome**: `TopAppBar` / `CenterAlignedTopAppBar` inside edge-to-edge `Scaffold` (`WindowInsets.safeDrawing`).
  - **Cards & lists**: `ElevatedCard` / `OutlinedCard` with `ListItem` and `HorizontalDivider` for Cameras, Schedules, Setup Checklist, and Settings groups.
  - **Actions & controls**: `Button`, `FilledTonalButton`, `OutlinedButton`, `FilledTonalIconButton`, `IconButton`, `Switch`, `Checkbox`, `FilterChip`, `AssistChip`, `InputChip`, and `OutlinedTextField`.
  - **Overlays & tooltips**: `ModalBottomSheet` for every **`ⓘ` setting explanation** and the **1-Tap Tapo Text Picker**; `PrimaryScrollableTabRow` for multi-camera schedule tabs; `Surface(tonalElevation = ...)` for translucent video HUD pills.
- **Compose Preview Architecture**: All 8 Mark 3 screens live as stateless, state-hoisted Material 3 `@Composable`s with Pixel 3 (`widthDp = 393, heightDp = 786`, plus Landscape `786×393`) `@Preview` functions under `com.babycam.ui.mockups` so design iterations render live in the **Android Compose Preview** pane via `android preview render`.

### 6.2 Activity & Screen Catalog (8 Screens)

| # | Screen / Activity Destination | Compose Route | FSM Mode | Key Interactive Elements & Invariants |
|---|---|---|---|---|
| **1** | **Live Monitor — Single-Camera Full-Screen** | `live/fullscreen/{cameraId}` | `ALERT_FULLSCREEN` / `MANUAL_VIEWING` | Animated live feed, auto `HD` pill with 1-tap `Auto -> Forced SD -> Forced HD` cycle (locked while recording), 1-tap **Split View**, prominent speaker Mute/Unmute (unmuted on wake), Snapshot & MP4 Rec (`Waiting for keyframe...`), amber `>5 s` **Stream Stalled** safety overlay, **collapsible `🕹 PTZ` button** (collapsed by default; expands pan/tilt-only 8-way D-pad with `2 s` watchdog, `Call.cancel()` + 3× `Stop`, zero presets/patrol), and **tappable Camera Quick-Switch Cards** below (Portrait) / right drawer (Landscape). Android manages display sleep natively. |
| **2** | **Live Monitor — Multi-Camera Split-Screen** | `live/split` | `ALERT_SPLIT_MULTI` / `MANUAL_VIEWING` | Adaptive grid for `2`, `3`, `4`, `5–6`, and `>6` cameras (`1x2`/`2x1`, `2x2`, `2x3`/`3x2`, scrollable with alerting cameras pinned to top), auto `SD` sub-stream per tile, pulsing alert badges, **single-camera audio focus** speaker button per tile (`1 AudioTrack` max), `TAPO_BABY_CRY` 30 s audio-priority dwell over `ONVIF_MOTION`, and 1-tap tile jump to Full-Screen. |
| **3** | **Setup Checklist & 0-Camera Empty State** | `setup/checklist` / `live/empty` | `SETTINGS_GUARD` / `LayoutMode.EMPTY` | Live-verified Android 15 (LineageOS 22.1+) checklist: Notification Access (+ sideloaded "Allow restricted settings" tip), Overlay (`SYSTEM_ALERT_WINDOW`), Battery Optimization, Notifications & Full-Screen Intent, DND warning, red critical **Developer Options `"Stay awake while charging" = OFF`** warning + Android Display Timeout shortcut, and Keystore credential health banner. Includes 0-camera empty state (zero streams). |
| **4** | **Camera Management List** | `settings/cameras` | `SETTINGS_GUARD` | Lists `1..N` configured cameras with simple per-camera On/Off switch only (E3: zero snooze/force-active), host:port & HD/SD info, PTZ capability tag, live **ONVIF `PullPoint` health badge** (`Connected`, `Reconnecting`, `Unsupported`, `Auth/Clock Error`), active schedule count shortcut, and `+ Add Camera`. |
| **5** | **Add / Edit Camera (ONVIF Scan + Manual)** | `settings/cameras/{id}` | `SETTINGS_GUARD` | 1-tap **ONVIF WS-Discovery LAN Scan** (`239.255.255.250:3702`, `MulticastLock`, RFC 1918 filter) alongside full **Manual Fallback** (LAN IP, port quick-picks `2020 Tapo` / `80` / `8000` / `8080`, Camera Account credentials in `camera_credentials` AES-GCM, **Test ONVIF & Fetch Profiles**, Tapo Camera Name, aliases, positive keywords, and negative exclusions). |
| **6** | **Per-Camera Schedule Editor + Weekly Coverage Strip** | `settings/schedules/{cameraId}` | `SETTINGS_GUARD` | Camera switcher tabs, compact **7-Day × 24h Weekly Coverage Strip** (`~168px` tall, live `"Armed now"` header, color-coded `Cry` / `Motion` / `Both`, vertical `"Now"` marker, overnight wrap bars, tap-segment to inspect/edit, tap-gap to `+ Cover`, live-updates while editing), plus schedule cards with On/Off switches and `ⓘ` tooltips on every control. |
| **7** | **Recent Alert Log & 1-Tap Text Picker** | `settings/logs` | `SETTINGS_GUARD` | Plain-English outcomes (`Woke screen`, `Split view`, `Outside schedule`, `Paused (editing)`), filter chips (`All`, `Woke`, `Ignored`, `Unmatched`), **Clear Log** action, and clickable Tapo entries opening the **1-Tap Text Picker** with live over-matching warning. |
| **8** | **Global Settings & Local Backup** | `settings/global` | `SETTINGS_GUARD` | Plain-English main settings (`Monitor for alerts`, `Screen turn-off timer`, `Default Split View audio`), **Backup & Restore** (`Include camera passwords` + Merge/Replace preview), collapsible **Advanced** (`Repeat-alert cooldown`, `Tapo app ID`, `Keep phone awake in background`, `Log grouped Tapo notifications`), and tappable **`ⓘ` tooltips** on every setting. |

### 6.3 Screen Navigation Map

All screens reside inside `MonitorActivity` (`singleTask`). Crossing from the **Live Viewing Zone** into the **Settings Guard Zone** emits `USER_ENTER_SETTINGS` (stopping/releasing all RTSP streams and suppressing wake hijacks). Exiting back to Live Viewing emits `USER_EXIT_SETTINGS` (`MANUAL_VIEWING`, zero retroactive alert hijack). Android's system screen timeout manages turning off the display natively.

```mermaid
flowchart TD
    %% System / External Entry & Exit Points
    SYS_IDLE["Phone Idle / Screen Off (Tapo Listener & ONVIF Still Running)"]
    SYS_ALERT["Tapo Notification (or ONVIF Motion) for Cam X (Schedule Active)"]
    SYS_LAUNCH["Manual Launcher Icon Tap"]
    SYS_OS_SET["External Android OS Settings (2m TTL · Cleared on Screen Off)"]

    subgraph LIVE ["Live Viewing Zone (Screen Awake · RTSP Active)"]
        S1["1. Live Full-Screen — Triggering Cam X (live/fullscreen/{cameraId})"]
        S2["2. Live Split-Screen (live/split)"]
    end

    subgraph GUARD ["Settings Guard Zone (SETTINGS_GUARD · Streams Released · No Wake Hijack)"]
        S3["3. Setup Checklist / Empty State (setup/checklist · live/empty)"]
        S8["8. Global Settings & JSON Backup (settings/global)"]
        S4["4. Camera Management List (settings/cameras)"]
        S5["5. Add / Edit Camera + ONVIF Scan (settings/cameras/{id})"]
        S6["6. Per-Camera Schedules (settings/schedules/{cameraId})"]
        S7["7. Alert Log + 1-Tap Text Picker (settings/logs)"]
    end

    %% Core wake-up cycle
    SYS_IDLE -->|"Alert Fires"| SYS_ALERT
    SYS_ALERT -->|"Wakes Screen & Opens Cam X (Unmuted)"| S1

    %% Manual entry routes
    SYS_LAUNCH -->|"1 Enabled Cam"| S1
    SYS_LAUNCH -->|"2+ Enabled Cams"| S2
    SYS_LAUNCH -->|"0 Cams or Missing Critical Perms"| S3

    %% Live Viewing transitions
    S1 <-->|"1-Tap Split / Auto-Split on 2nd Cam Alert / Tile Tap"| S2
    S1 -->|"Log HUD Button"| S7
    S1 -->|"Settings Gear"| S8
    S2 -->|"Settings Gear"| S8
    S2 -->|"Log Shortcut"| S7

    %% Return to idle (Android turns screen off while listener stays running)
    S1 -->|"Android Idle Timeout / Power Button"| SYS_IDLE
    S2 -->|"Android Idle Timeout / Power Button"| SYS_IDLE
    GUARD -.->|"Screen Off / Background (clears Guard)"| SYS_IDLE

    %% Settings Hub (S8) & Sub-screens
    S8 -->|"Checklist"| S3
    S8 -->|"Cameras"| S4
    S8 -->|"Schedules"| S6
    S8 -->|"Alert Log"| S7
    S8 -->|"Back (USER_EXIT_SETTINGS)"| S2

    %% Setup Checklist & Empty State (S3)
    S3 <-->|"Permission / Dev Options Deep-Links"| SYS_OS_SET
    S3 -->|"Empty: Scan / Add Camera"| S5
    S3 -->|"Empty: Import Backup"| S8

    %% Cameras, Edit, Schedules
    S4 -->|"Add / Edit"| S5
    S4 -->|"Schedules Button"| S6
    S4 -->|"View Button (Exit Guard)"| S1
    S5 -->|"Save / Back"| S4
    S6 -->|"Back"| S4
    S7 -->|"Back (Returns to Caller)"| S1
```

### 6.4 Review & Iteration Checklist

Use this tracking table as we review each screen one by one and advance from **Mark 1** -> **Mark 2** -> ...:

| Screen # | Screen Name | Review Status | Applied in Mark 2–3 / Next Changes |
|---|---|---|---|
| 1 | Live Monitor — Full-Screen | **Updated in Mark 2** | Collapsible `PTZ` button + tappable Camera Quick-Switch Cards |
| 2 | Live Monitor — Split-Screen | Ready for review | Clean OS-managed sleep HUD + `Log` shortcut |
| 3 | Setup Checklist & Empty State | **Updated in Mark 3** | Deduplicated #1 "Allow screen to sleep while charging" + plain-English copy + `ⓘ` tooltips + Pixel 3 charger tip + conditional Keystore banner |
| 4 | Camera Management List | **Updated in Mark 3** | Plain-English motion health badges (`Motion alerts: Active`) |
| 5 | Add / Edit Camera | **Updated in Mark 3** | Plain-English labels + `ⓘ` tooltips + collapsible `Advanced` (custom RTSP links & cry phrases) |
| 6 | Per-Camera Schedule Editor | **Updated in Mark 3** | Added interactive **7-Day × 24h Weekly Coverage Strip** (live overnight wrap, tap-to-inspect/cover) + `ⓘ` tooltips |
| 7 | Alert Log & 1-Tap Text Picker | **Updated in Mark 3** | Plain-English outcomes & simplified picker labels |
| 8 | Global Settings & Local Backup | **Updated in Mark 3** | Plain-English copy + `ⓘ` tooltips + collapsible `Advanced` (`Keep phone awake in background`, cooldown, Tapo ID, grouped logs) |

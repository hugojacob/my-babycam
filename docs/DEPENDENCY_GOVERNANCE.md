# BabyCam Pre-Built Dependency Governance (`R2`)

**Status**: Approved with Guardrails  
**Audit Date**: 2026-12-30  
**Target Platform**: Google Pixel 3 (`blueline`), Android 15+ (`minSdk = 35`, `targetSdk = 35`, `compileSdk = 36`, LineageOS 22.1+), 100% local Wi-Fi LAN, Hard Exclusions `E1–E9`  
**Source Challenge Record**: `DEPENDENCY_CHALLENGE.md` (R2 Pre-Built Dependency Governance Challenger)

---

## Executive Summary

Before implementing `:core:*`, `:app`, and `tools/e2e/`, all 6 major pre-built framework, library, and host-binary choices underwent a structured devil's-advocate challenge against alternatives, license constraints, Android 15 platform rules, Tapo camera quirks, and Hard Exclusions `E1–E9`. All 6 choices were **APPROVED WITH GUARDRAILS** and their mitigations are enforced directly in the codebase.

| # | Dependency / Choice | Alternatives Evaluated | Verdict | Key Guardrails Enforced |
|---|---|---|---|---|
| **1** | **Jetpack Media3 `1.8.0`** (`exoplayer`, `exoplayer-rtsp`, `muxer`, `common`) | `org.videolan.android:libvlc-all` AAR, Custom FFmpeg JNI | **ACCEPT WITH GUARDRAILS** | Interface isolation (`StreamPlayer`/`StreamPlayerFactory`), RTP-over-TCP, `TapoSdpSanitizer`, serialized `TEARDOWN` + `300 ms` settle, recording tier lock, off-thread `FragmentedMp4Muxer`, `> 5 s` stall watchdog, `LogSanitizer.redact()` |
| **2** | **Custom Pure-Kotlin `:core:onvif`** (`OkHttp 4.12.0` + `XmlPullParser`) | `sproctor/ONVIF-Camera-Kotlin`, `Hyeon-moGu/onvif-java`, `rburgst/okhttp-digest`, `gSOAP` | **ACCEPT WITH GUARDRAILS** | `compileOnly(xmlpull)` + `testImplementation(kxml2)`, XXE / `> 256 KB` / redirect blocks, XML escaping, `LocalSubnetValidator`, 1-retry Digest lockout guard, 60 s clock-skew rate limit, `Call.cancel()` + 3x `Stop`, `1_000 ms` early-EOF floor, zero preset/tour RPCs (`E2`) |
| **3** | **Room `2.8.5` + Direct Keystore `AES/GCM/NoPadding` + DataStore `1.3.0`** | `androidx.security:security-crypto`, `SQLCipher` | **ACCEPT WITH GUARDRAILS** | Fresh 12-byte `SecureRandom` IV + `cameraId` AAD + `setUserAuthenticationRequired(false)`, `Corrupted` state pauses `PullPoint` & prompts re-entry, `ON DELETE CASCADE`, `allowBackup="false"`, `PBKDF2WithHmacSHA256` (310k) + GCM header AAD export |
| **4** | **Jetpack Navigation 3 `1.1.7`** (`lifecycle-viewmodel-navigation3:2.10.0`) | Navigation 2 (`navigation-compose`) | **ACCEPT WITH GUARDRAILS** | Single `LiveMonitor` root driven by `WakeAlertStateMachine`, Settings routes synced to `SETTINGS_GUARD`, `clearSettingsBackStackEvents` pop on alert wake, `rememberViewModelStoreNavEntryDecorator()`, stateless `@Preview`s |
| **5** | **Pure-Kotlin ITU-T G.711 LUT `DecoderAudioRenderer` Fallback** | `media3-decoder-ffmpeg` NDK build | **ACCEPT WITH GUARDRAILS** | Strictly gated by `MediaCodecList` check, pooled `SimpleDecoderOutputBuffer` (zero per-packet heap churn), honors `TRACK_TYPE_AUDIO` disablement, ITU-T reference vector tests |
| **6** | **Host E2E Test Binaries** (`mediamtx v1.23.0` [MIT] + `ffmpeg 9.0.2` [GPLv3]) | Bundled test assets, pure unit mocks | **ACCEPT WITH GUARDRAILS** | Strictly host-only under `tools/e2e/`, never referenced in Gradle or packaged in APK (`unzip -l` gate), `command -v` resolution, `trap cleanup EXIT INT TERM`, paired with Tapo quirk fixtures |

---

## 1. Jetpack Media3 `1.8.0` vs. `libvlc-all` AAR vs. Custom FFmpeg JNI

### Alternatives Evaluated
- **`org.videolan.android:libvlc-all` AAR**: Uses `live555` + `libavformat`, tolerating non-standard RTSP/SDP and exotic audio codecs without NDK maintenance, but adds ~15–25 MB per ABI (~75–83 MB AAR), carries LGPL-2.1 relinking obligations, does not integrate with Media3 `TrackSelectionParameters` single-`AudioTrack` control or `VideoFrameMetadataListener`, and risks higher CPU/thermal load when software decoding on Pixel 3.
- **Custom FFmpeg JNI**: Offers direct `AVPacket` demuxing and remuxing, but adds NDK/CMake maintenance, native crash risk, JNI memory-pinning hazards, and zero wake-to-first-frame improvement (bounded by camera IDR interval and SDM845 Venus hardware decode).

### Devil's-Advocate Findings
1. `@UnstableApi` coupling in `RecordingTeeMediaSource` (`CompositeMediaSource<Void>`, `SampleStream.readData`, unflipped `DecoderInputBuffer.data` read via `0 until position()`, and Media3 `1.8.0`'s renamed `FragmentedMp4Muxer.Builder.setSampleCopyingEnabled(true)`).
2. Tapo C200 firmware enforces strict 2–3 concurrent RTSP session limits (reporting slot exhaustion as `401`) and emits non-standard `m=application/TP-Link` SDP media lines.
3. MP4 muxing cannot store raw G.711 PCMU/PCMA directly and must transcode G.711 -> PCM16 -> AAC (upsampling `8 kHz` -> `16 kHz` / `c2.android.aac.encoder` fallback) while handling RTCP Sender Report PTS jumps.

### Approved Guardrails & Enforcement
- **Interface Isolation**: `:app` depends solely on `StreamPlayer` and `StreamPlayerFactory` (`core/streaming/src/main/kotlin/com/babycam/core/streaming/StreamContracts.kt`), never importing `ExoPlayer`, `RtspMediaSource`, or `FragmentedMp4Muxer`.
- **Tapo RTSP & Session Discipline**: `Media3StreamPlayer` forces `setForceUseRtpTcp(true)`, `DefaultLoadControl(500, 1500, 200, 400)`, `handleAudioFocus = false`, `TapoSdpSanitizingSocketFactory` (`TapoSdpSanitizer`), serialized `stop()` + `300 ms` `TEARDOWN` settle on tier switches, recording tier lock (`RtspStreamManager.isTierLocked`), and jittered reconnect backoff (`2s -> 4s -> 8s -> 15s -> 30s`).
- **Safe Recording Tee & Muxer**: `RecordingTeeMediaSource` (`PacketTeedRecorder`) copies samples off ExoPlayer's playback thread via pooled byte arrays into a bounded `Channel` drained on `Dispatchers.IO`, skips `FLAG_PEEK`/`FLAG_OMIT_SAMPLE_DATA`, waits for first H.264/H.265 keyframe, rebases PTS monotonically, uses `AnnexBToAvccConverter.DEFAULT`, falls back to video-only MP4 if AAC encoder initialization fails, and finalizes under `NonCancellable` (`1_500 ms` bound) with startup `IS_PENDING = 1` orphan sweeping (`MediaCaptureManager.sweepOrphanedPendingMedia`).
- **Decoder & Audio Protections**: `BabyCamRenderersFactory` enables `setEnableDecoderFallback(true)` with `SoftwareOnlyMediaCodecSelector` on `ERROR_INSUFFICIENT_RESOURCE`, `VideoFrameMetadataListener` triggers `STALLED` recovery after `> 5 s`, `AudioFocusController` limits split-screen to max 1 open `AudioTrack`, and `LogSanitizer.redact()` masks credentials in all error strings.

---

## 2. Custom Pure-Kotlin `:core:onvif` (`OkHttp 4.12.0` + `XmlPullParser`) vs. 3rd-Party ONVIF Libraries

### Alternatives Evaluated
- **`sproctor/ONVIF-Camera-Kotlin` (MIT)**: Supports WS-Discovery and Media1/Media2 discovery, but lacks PTZ and `PullPoint` event subscriptions and introduces Ktor dependencies.
- **`Hyeon-moGu/onvif-java` (Apache-2.0)**: Covers Media1, PTZ, and `PullPoint`, but lacks Media2 support, Android `WifiNetworkBinding` (`Network.bindSocket`), preemptive `Call.cancel()` on PTZ `Stop`, `MonotonicClock` lease anchoring, and Tapo `127.0.0.1` `SubscriptionReference` transport normalization.
- **`rburgst/okhttp-digest` / `gSOAP`**: `okhttp-digest` targets RFC 2617 MD5 without SHA-256 or clock-skew auto-resync coordination; `gSOAP` introduces GPLv2/commercial licensing and NDK bloat.

### Devil's-Advocate Findings
1. Adding `kxml2` as `implementation` collides with `android.jar`'s `org.xmlpull.v1.XmlPullParser` during AGP dexing.
2. Hand-rolled XML/HTTP handling risks XXE/DTD DoS, XML injection from unescaped credentials/tokens, HTTP Digest lockout loops on wrong passwords, and off-LAN SSRF via redirects or malicious `XAddrs`/`SubscriptionReference` URLs.
3. Unbounded early-EOF `PullMessages` responses from Tapo firmware can flood the camera HTTP server.

### Approved Guardrails & Enforcement
- **Packaging Guard**: `:core:onvif` declares `compileOnly(libs.xmlpull)` and `testImplementation(libs.kxml2)`, while `:app` injects `AndroidXmlPullParserProvider` (`android.util.Xml.newPullParser()`).
- **XML & SSRF Hardening**: `XmlHardening` rejects payloads `> 256 KB` or containing `<!DOCTYPE`/`<!ENTITY` before parsing and XML-escapes all outbound interpolated fields; `OnvifMediaPtzClient` disables redirects (`followRedirects(false)`, `followSslRedirects(false)`); `LocalSubnetValidator` enforces RFC 1918 IPv4 literals (no DNS resolution) across `XAddrs`, `GetServices`, `GetStreamUri`, and `normalizeSubscriptionTransportUrl`.
- **Auth & Clock-Skew Safety**: `OnvifDigestAuthenticator` aborts after 1 retry unless `stale=true`; clock-skew resync (`GetSystemDateAndTime`) is rate-limited to once per `60 s` per camera; `CredentialReadResult.Corrupted` pauses `PullPoint` to avoid camera lockouts.
- **Crib-Safe PTZ & E2**: `OnvifMediaPtzClient` exposes zero preset/home/tour methods (`E2`), falls back cleanly when `<tptz:Timeout>` faults, and `stopPtz()` cancels in-flight `ContinuousMove` `Call`s before 3x retried `Stop` (`0/150/400 ms`). `OnvifEventSubscriber` enforces a `1_000 ms` early-EOF floor and keeps `1_500 ms` `Unsubscribe` outside the reconnect mutex.

---

## 3. Room `2.8.5` + Direct Android Keystore `AES/GCM/NoPadding` + DataStore `1.3.0` vs. `security-crypto` / `SQLCipher`

### Alternatives Evaluated
- **`androidx.security:security-crypto`**: Officially deprecated by Jetpack, backed by synchronous `SharedPreferences` I/O, and prone to Tink-vs-Keystore corruption crashes on custom ROMs.
- **`SQLCipher`**: Encrypts the full SQLite database at rest, but adds ~5–8 MB of native `.so` binaries across ABIs and creates boot-unlock key-derivation complexity for headless `BootAndUpdateReceiver` monitoring on a dedicated no-PIN home LAN device.

### Devil's-Advocate Findings
1. Direct `AES/GCM/NoPadding` fails catastrophically on IV reuse or missing AAD, and `setUserAuthenticationRequired(true)` breaks headless boot decryption.
2. LineageOS OTAs or Keystore corruption can raise `GeneralSecurityException`, which could trigger retry loops or crash loops if unhandled.
3. Room `2.8.5` throws on post-close DAO access, and cloud backup (`allowBackup="true"`) would violate `E1` and restore unreadable Keystore ciphertexts.

### Approved Guardrails & Enforcement
- **GCM Hygiene & Recovery**: `AndroidKeystoreCredentialVault` generates a fresh 12-byte `SecureRandom` IV per write, binds `cameraId.toByteArray(UTF_8)` as AAD, sets `setUserAuthenticationRequired(false)` for headless boot, catches `GeneralSecurityException` as `CredentialReadResult.Corrupted` (setting `requiresPasswordReentry = true`, pausing `PullPoint`, and surfacing a Setup Checklist banner), and lazily regenerates the master key on next `savePassword()`.
- **Schema & Backup Isolation**: Passwords reside solely in `camera_credentials` (`ForeignKey` `ON DELETE CASCADE` to `cameras`); `AndroidManifest.xml` enforces `android:allowBackup="false"`, `android:fullBackupContent="false"`, and `android:dataExtractionRules="@xml/data_extraction_rules"`.
- **Hardened Export**: `ConfigBackupManager` enforces `<= 2 MB` import size, validates LAN-only hosts via `LocalSubnetValidator`, uses `PBKDF2WithHmacSHA256` (`310_000` iterations, 16-byte random salt) -> `AES/GCM/NoPadding` with canonical header AAD, and commits atomically via `database.withTransaction`.

---

## 4. Jetpack Navigation 3 `1.1.7` vs. Navigation 2

### Alternatives Evaluated
- **Navigation 2 (`navigation-compose`)**: Mature `NavController` semantics, but explicitly rejected by the `R4` mandate requiring Jetpack Navigation 3 (`1.1.7` + `lifecycle-viewmodel-navigation3:2.10.0`).

### Devil's-Advocate Findings
1. User-owned `NavBackStack` state can desynchronize from `WakeAlertStateMachine` (`SETTINGS_GUARD` vs live viewing) on system Back gestures or incoming alert wakes if live layout changes are pushed onto the back stack.
2. Placing `NavDisplay` inside `@Preview` functions can break headless Compose preview rendering.

### Approved Guardrails & Enforcement
- **Live Root vs. Guarded Settings**: `BabyCamNavHost` keeps `BabyCamRoute.LiveMonitor` as a single root `NavKey` whose Fullscreen/Split rendering is driven reactively by `WakeAlertState` (never pushing live layout transitions onto the back stack).
- **Deterministic `SETTINGS_GUARD` Sync**: Entering Settings/Setup/Cameras/Schedules/Logs dispatches `WakeAlertAction.UserEnterSettings`; popping back to `LiveMonitor` via top-bar or `NavDisplay.onBack` dispatches `UserExitSettings`; `AlertCoordinator.clearSettingsBackStackEvents` resets the back stack to `[LiveMonitor]` on `EXTRA_FROM_ALERT_WAKE`.
- **Decorators & Previews**: Uses `rememberNavBackStack`, `rememberSaveableStateHolderNavEntryDecorator()`, and `rememberViewModelStoreNavEntryDecorator()`; all `@Preview` composables in `com.babycam.ui.mockups.*` are pure/stateless with zero `NavDisplay`.

---

## 5. Pure-Kotlin ITU-T G.711 LUT `DecoderAudioRenderer` Fallback vs. `media3-decoder-ffmpeg` NDK Build

### Alternatives Evaluated
- **`media3-decoder-ffmpeg` NDK Build**: Supports G.711/ADPCM/G.726, but Google Maven ships no prebuilt AAR, requiring an NDK + CMake + cross-compiled FFmpeg build and native JNI maintenance even though Android 15 (AOSP / LineageOS 22.1+) already ships `c2.android.g711.mlaw.decoder` and `c2.android.g711.alaw.decoder`.

### Devil's-Advocate Findings
1. Custom `DecoderAudioRenderer` (`@UnstableApi`) can cause GC churn if buffers are allocated per 20 ms RTP packet.
2. Scope is intentionally limited to PCMU (`audio/g711-mlaw`) and PCMA (`audio/g711-alaw`).

### Approved Guardrails & Enforcement
- **Codec-Probe Gating**: `BabyCamRenderersFactory` instantiates `G711FallbackAudioRenderer` strictly when `G711SupportDetector.inspectPlatformCodecs().needsAnyFallback` is true.
- **Zero-Allocation Decoding**: `G711Codec.decodeInto` decodes directly into pooled `SimpleDecoderOutputBuffer`s with zero per-packet allocations, verified against `g711_reference_vectors.hex` (ITU-T G.711 1988 Tables 1 & 2).
- **Single-`AudioTrack` Compliance**: `G711FallbackAudioRenderer` honors ExoPlayer's `TRACK_TYPE_AUDIO` disablement on non-focused split tiles.

---

## 6. Host E2E Test Binaries (`mediamtx v1.23.0` + `ffmpeg 9.0.2`) — Host-Only Test Isolation

### Alternatives Evaluated
- **Pure Unit Mocks / Bundled Media Assets**: Cannot exercise real Media3 `RtspMediaSource` RTP-over-TCP parsing, `MediaCodec` H.264/AAC/G.711 decoding, or `FragmentedMp4Muxer` on an Android emulator.

### Devil's-Advocate Findings
1. Local Homebrew `ffmpeg 9.0.2` is compiled with `--enable-gpl --enable-version3 --enable-libx264 --enable-libx265 --enable-openssl` (**GPLv3**), while `mediamtx v1.23.0` is **MIT**. Any leakage of `ffmpeg` libraries into the APK would create GPLv3 licensing exposure.
2. Unclean test exits could leave orphan host processes holding `:8554` / `:8088`, and synthetic `ffmpeg` streams alone do not exercise Tapo `m=application/TP-Link` SDP or `127.0.0.1` `SubscriptionReference` quirks.

### Approved Guardrails & Enforcement
- **Zero APK Bundling**: Neither `mediamtx` nor `ffmpeg` appears anywhere in `gradle/libs.versions.toml`, `build.gradle.kts`, `jniLibs`, or `assets`. The deterministic script `tools/verify_apk_isolation.sh` (invoked by `docker/scripts/run_unit_and_build.sh`, CI, and `tools/e2e/run_e2e_emulator.sh`) inspects both Debug and Release APKs via `unzip -Z1` and enforces zero matches for `ffmpeg`, `mediamtx`, `libvlc`, `libav*`, `libsw*`, or `libx264/265`.
- **Clean Host Harness**: `tools/e2e/run_e2e_emulator.sh` resolves tools via `command -v` (with `/opt/homebrew/bin` and Android SDK fallbacks), tears down all spawned processes via `trap cleanup EXIT INT TERM`, and pairs real `mediamtx`/`ffmpeg` E2E tests (`BabyCamE2eTest`) with `mock_onvif_server.py` and Tapo-quirk unit fixtures (`tapo_c200_describe.sdp`, `tapo_pullpoint_*.xml`).

---

## Sign-Off Record

- **Governance Decision**: **ALL 6 DEPENDENCY CHOICES APPROVED WITH GUARDRAILS** (2026-12-30)
- **Verification**: Enforced across `:core:model`, `:core:alerts`, `:core:onvif`, `:core:data`, `:core:streaming`, `:app`, and `tools/e2e/`.

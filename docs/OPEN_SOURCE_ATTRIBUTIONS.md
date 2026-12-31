# BabyCam Open Source Attributions & Third-Party Notices (`R2`)

This document records all third-party libraries declared in `gradle/libs.versions.toml`, host-only test binaries used by `tools/e2e/`, external technical standards referenced by BabyCam, and explicit confirmation regarding code provenance.

---

## 1. Android / Kotlin / JVM Dependencies (`gradle/libs.versions.toml`)

### Runtime & Application Libraries

| Component | Maven Coordinates | Version | License |
|---|---|---|---|
| **AndroidX Core KTX** | `androidx.core:core-ktx` | `1.18.0` | Apache-2.0 |
| **AndroidX Activity Compose** | `androidx.activity:activity-compose` | `1.13.0` | Apache-2.0 |
| **AndroidX Lifecycle (Runtime, Compose, ViewModel)** | `androidx.lifecycle:lifecycle-runtime-ktx`, `lifecycle-runtime-compose`, `lifecycle-viewmodel-compose` | `2.10.0` | Apache-2.0 |
| **Jetpack Compose BOM & UI / Material 3** | `androidx.compose:compose-bom` (`ui`, `ui-tooling-preview`, `material3`, `material-icons-extended`) | `2026.03.01` | Apache-2.0 |
| **Jetpack Navigation 3** | `androidx.navigation3:navigation3-runtime`, `navigation3-ui` | `1.1.7` | Apache-2.0 |
| **AndroidX Lifecycle ViewModel Navigation 3** | `androidx.lifecycle:lifecycle-viewmodel-navigation3` | `2.10.0` | Apache-2.0 |
| **Kotlinx Coroutines** | `org.jetbrains.kotlinx:kotlinx-coroutines-core`, `kotlinx-coroutines-android` | `1.10.2` | Apache-2.0 |
| **Kotlinx Serialization JSON** | `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.11.0` | Apache-2.0 |
| **Jetpack Media3** | `androidx.media3:media3-exoplayer`, `media3-exoplayer-rtsp`, `media3-muxer`, `media3-common` | `1.8.0` | Apache-2.0 |
| **AndroidX Room** | `androidx.room:room-runtime`, `room-ktx`, `room-compiler` | `2.8.5` | Apache-2.0 |
| **AndroidX DataStore Preferences** | `androidx.datastore:datastore-preferences` | `1.3.0` | Apache-2.0 |
| **OkHttp** | `com.squareup.okhttp3:okhttp` | `4.12.0` | Apache-2.0 |
| **XMLPull API** *(compileOnly in `:core:onvif`; provided by Android OS at runtime)* | `xmlpull:xmlpull` | `1.1.3.1` | Public Domain |

### Build Plugins & Toolchain Dependencies

| Plugin / Tool | Coordinates / ID | Version | License |
|---|---|---|---|
| **Android Gradle Plugin (AGP)** | `com.android.application`, `com.android.library` | `9.0.1` | Apache-2.0 |
| **Kotlin & Compose Compiler Plugins** | `org.jetbrains.kotlin.jvm`, `org.jetbrains.kotlin.plugin.compose`, `org.jetbrains.kotlin.plugin.serialization` | `2.3.20` | Apache-2.0 |
| **KSP (Kotlin Symbol Processing)** | `com.google.devtools.ksp` | `2.3.16` | Apache-2.0 |

### Test-Only Libraries (Excluded from Release / Debug APK Runtime)

| Component | Maven Coordinates | Version | License |
|---|---|---|---|
| **JUnit 4** | `junit:junit` | `4.13.2` | EPL-1.0 |
| **JUnit 5 (Jupiter & Platform Launcher)** | `org.junit.jupiter:junit-jupiter`, `org.junit.platform:junit-platform-launcher` | `5.11.4` | EPL-2.0 |
| **Kotlinx Coroutines Test** | `org.jetbrains.kotlinx:kotlinx-coroutines-test` | `1.10.2` | Apache-2.0 |
| **Robolectric** | `org.robolectric:robolectric` | `4.16` | MIT |
| **Turbine** | `app.cash.turbine:turbine` | `1.2.1` | Apache-2.0 |
| **OkHttp MockWebServer** | `com.squareup.okhttp3:mockwebserver` | `4.12.0` | Apache-2.0 |
| **kXML 2** *(`testImplementation` only in `:core:onvif`)* | `net.sf.kxml:kxml2` | `2.3.0` | MIT / BSD-style |
| **AndroidX Test & Espresso** | `androidx.test:core`, `androidx.test:runner`, `androidx.test.ext:junit`, `androidx.test.espresso:espresso-core` | `1.7.0` / `1.3.0` / `3.7.0` | Apache-2.0 |
| **AndroidX UI Automator** | `androidx.test.uiautomator:uiautomator` | `2.3.0` | Apache-2.0 |
| **AndroidX Room Testing** | `androidx.room:room-testing` | `2.8.5` | Apache-2.0 |
| **Roborazzi** *(library + Compose + JUnit rule + Gradle plugin)* | `io.github.takahirom.roborazzi:roborazzi`, `roborazzi-compose`, `roborazzi-junit-rule` | `1.85.0` | Apache-2.0 |
| **Jetpack Compose UI Test** | `androidx.compose.ui:ui-test-junit4`, `ui-test-manifest` | BOM `2026.03.01` | Apache-2.0 |

---

## 2. Host-Only E2E Verification Binaries (Strictly Excluded from APK)

The end-to-end emulator harness under `tools/e2e/` uses two pre-built binaries installed on the **macOS host** strictly to generate live RTSP test streams during instrumentation/emulator verification. Neither binary (nor any shared library thereof) is referenced in Gradle, linked via JNI, or packaged inside `app-debug.apk` or `app-release.apk`.

| Host Binary | Version | License | Usage & Isolation Boundary |
|---|---|---|---|
| **MediaMTX** (`bluenviron/mediamtx`) | `v1.23.0` | **MIT** | Runs on the macOS host (`127.0.0.1:8554`, reachable by the emulator at `10.0.2.2:8554`) via `tools/e2e/run_e2e_emulator.sh` and `tools/e2e/mediamtx.yml`. |
| **FFmpeg** (`ffmpeg` Homebrew build) | `9.0.2` | **GPLv3** *(built with `--enable-gpl --enable-version3 --enable-libx264 --enable-libx265 --enable-openssl`)* | Runs **strictly on the macOS host** to publish synthetic H.264 + PCMU/AAC RTSP test streams into MediaMTX during E2E runs. **Verified absent from APK** via `unzip -l app/build/outputs/apk/debug/app-debug.apk \| grep -E "ffmpeg\|mediamtx\|libvlc"`. |
| **Python 3 Standard Library** | `3.15.x` | **PSF License** | Powers `tools/e2e/mock_onvif_server.py` on the macOS host using only Python standard-library modules (`http.server`, `xml.etree.ElementTree`, `hashlib`, `threading`). |

---

## 3. Technical Standards & Protocol Specifications Referenced

- **ITU-T Recommendation G.711 (1988)** — *Pulse code modulation (PCM) of voice frequencies* (Table 1 A-law & Table 2 mu-law):
  - Implemented independently as 256-entry lookup tables in `core/streaming/src/main/kotlin/com/babycam/core/streaming/impl/G711FallbackAudioRenderer.kt` (`G711Codec`) and verified against reference vectors in `core/streaming/src/test/resources/fixtures/g711_reference_vectors.hex`.
- **ONVIF Core, Media (`trt`), Media2 (`tr2`), PTZ (`tptz`), and Events (`tev`) Specifications**:
  - Public XML schemas and SOAP actions (`onvif.org`), OASIS WS-BaseNotification (`wsn/b-2`), OASIS WS-Security UsernameToken Profile 1.0, OASIS WS-Addressing (`2004/08`), OASIS WS-Discovery (`2005/04`), and IETF RFC 2617 / RFC 7616 HTTP Digest Authentication.

---

## 4. Open-Source Code Copying & Reference Confirmation

- **Zero Verbatim Code Copied**: Confirming as of 2026-12-30 that **no source code was copied verbatim** from any third-party open-source project into BabyCam (`:app`, `:core:*`, or `tools/e2e/`).
- **Conceptual / Fixture Cross-Checks**:
  - During design of `:core:onvif`, public ONVIF SOAP envelope structures, namespace URIs (`tds`, `trt`, `tr2`, `tptz`, `tev`, `wsnt`, `wsa`, `wsse`), and Tapo C200 protocol behavior (such as `CellMotionDetector/Motion` topic formatting and `127.0.0.1` `SubscriptionReference` quirks) were cross-checked against public ONVIF/OASIS specifications and community ONVIF implementations:
    - `sproctor/ONVIF-Camera-Kotlin` (**MIT**): referenced conceptually for WS-Discovery `Probe` / `ProbeMatches` and Media1/Media2 service namespace handling.
    - `Hyeon-moGu/onvif-java` (**Apache-2.0**): referenced conceptually for Media1 `GetProfiles`/`GetStreamUri`, PTZ `ContinuousMove`/`Stop`, and `PullPoint` SOAP envelope structure.
  - All Kotlin parser, digest authenticator, security hardening, and PullPoint state machine implementations in `core/onvif/src/main/kotlin/com/babycam/core/onvif/` and all sanitized XML test fixtures in `core/onvif/src/test/resources/fixtures/` were authored cleanly from scratch.

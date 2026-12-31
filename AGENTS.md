<!--
  Copyright (c) 2026 Hugo Drumond Jacob
  SPDX-License-Identifier: MIT
-->

# AGENTS.md — BabyCam Agent Instructions

This file defines mandatory rules, architectural invariants, skill requirements, and verification steps for AI coding agents working in this repository.

---

## 1. Project Snapshot

- **App:** BabyCam — 100% local-LAN Android 15+ ONVIF + Tapo baby monitor app targeting a dedicated Pixel 3 (`blueline`, LineageOS 22.1+, wired USB-C charger, no lockscreen PIN/pattern).
- **Platform & Toolchain:** `minSdk = 35`, `targetSdk = 35`, `compileSdk = 36`, Java 21, Material 3 Jetpack Compose (OLED-friendly dark default), Jetpack Navigation 3.
- **Modules (acyclic):** `:core:model`, `:core:alerts`, `:core:onvif`, `:core:data`, `:core:streaming`, `:app`.
- **JDK portability:** Never hardcode `org.gradle.java.home` in `gradle.properties`. Linux Docker/CI uses `JAVA_HOME` (Temurin 21); macOS falls back to Android Studio's JBR inside `./gradlew`.

---

## 2. Mandatory `android-cli` & Official Android Skills Policy

Whenever the **`android-cli`** skills and official Android skills are available in your environment, you **MUST** read and use the relevant skills rather than improvising ad-hoc shell commands or manual reviews.

### Core `android-cli` Plugin Skills

| Skill | When to use |
|---|---|
| `android-cli` | Installing/running APKs, managing AVDs/SDK components, inspecting APK/AAB/AAR artifacts, capturing screenshots/UI layouts, listing Compose previews, looking up official Android docs, and discovering/installing official Android skills. |
| `compose-preview` | Rendering and visually reviewing Jetpack Compose `@Preview` functions in the Android Compose Preview pane after any UI change (always via the sidecar HTTP API — never run `android preview render` directly if the sidecar is active). |
| `android-device-hub` | Listing, starting, stopping, mirroring, or inspecting AVDs and physical devices via the Android Device Hub sidecar (`android layout`, `android screen`, `adb`). |

### Official Android Skills (Installable via `android-cli`)

| Skill | When to use |
|---|---|
| `android-permissions-security` | Any change touching `AndroidManifest.xml`, permissions, `ForegroundService`, `NotificationListenerService`, `BroadcastReceiver`, IPC boundaries, or runtime permission flows. |
| `android-intent-security` | Any change handling incoming/outgoing `Intent`s, deep links, `PendingIntent`s, `fullScreenIntent`, or exported components. |
| `navigation-3` | Any change to routes, backstack, `NavDisplay`, deep links, ViewModel scoping, or navigation state sync. |
| `testing-setup` | Adding or updating unit, Robolectric, Roborazzi screenshot, Compose UI, or instrumentation/E2E test infrastructure. |
| `anr-audit-and-fix` | Any change touching main-thread work, Binder IPC, SAF/file I/O, Keystore, network/multicast sockets, WakeLocks, or startup paths. |
| `jetpack-compose-performance` | Optimizing live video overlays, split-screen tiles, PTZ controls, or diagnosing Compose recompositions and dropped frames. |
| `android-profiler` | Recording or analyzing Perfetto system traces, memory/heap profiles, startup latency, or battery/wakelock telemetry on a device/emulator. |
| `r8-analyzer` | Enabling or tuning R8/ProGuard minification (`isMinifyEnabled = true`) and auditing keep rules in `app/proguard-rules.pro` or module `consumer-rules.pro`. |
| `android-jni-security` | Required only if native C/C++ JNI code or shared libraries are ever introduced (BabyCam is currently pure Kotlin/JVM). |

### Mandatory Pull Request Disclosure Rule

> **IMPORTANT:** If any applicable skill listed above is **not available** in your agent environment (or could not be executed), you **MUST explicitly state this in the Pull Request description**—listing which skills were unavailable/skipped, why, and what fallback verification was performed. Do not silently omit them.

Include a section like this in every PR description:

```markdown
### Android Skills & Verification
- **Used:** `android-cli`, `compose-preview`, `testing-setup`, ...
- **Not applicable to this change:** `android-jni-security`, ...
- **Unavailable in environment (fallback used):** _(state "None" if all applicable skills were available, or explicitly list missing skills and the fallback checks performed)_
```

---

## 3. Non-Negotiable Architectural Invariants (Hard Exclusions E1–E9 & R2)

Every PR must preserve all of the following invariants:

1. **E1 — 100% Local LAN Only:** Zero cloud endpoints, zero analytics/telemetry, `android:allowBackup="false"`, `data_extraction_rules.xml`, and strict RFC 1918 IPv4 literal validation via `LocalSubnetValidator` (no DNS hostnames).
2. **E2 — Pan/Tilt-Only ONVIF PTZ:** Continuous pan/tilt + `Stop` only. Never implement or call ONVIF presets or patrol/tour APIs (`GotoPreset`, `SetPreset`, `GetPresets`, `GetPresetTours`).
3. **E3 — Simple On/Off Switches Only:** Per-camera and per-schedule On/Off switches only. Never add temporary snooze or force-active overrides.
4. **E4 — Read-Only Tapo Notification Listener:** `TapoNotificationListenerService` must never call `cancelNotification`, `snoozeNotification`, or mutate Tapo notifications.
5. **E5 — OS-Managed Screen Sleep:** Never use `FLAG_KEEP_SCREEN_ON`, custom wake countdown timers, "Keep Awake" / "Sleep Now" buttons, or Device Admin / Accessibility APIs. Repeat alerts extend Android's idle timer only via a brief `ON_AFTER_RELEASE` wake lock release.
6. **E6 — Untouched Brightness & Volume:** Never modify `SCREEN_BRIGHTNESS` or `STREAM_MUSIC` volume.
7. **E7 — Silent Wake Notification:** Full-screen wake notification channel must remain silent (no extra chime, vibration, or LED; live room audio plays only once unmuted).
8. **E8 — Zero Background Audio When Screen Is Off:** Tear down all RTSP players and audio tracks immediately when the display turns off (`0` active BabyCam tracks in `AudioFlinger`).
9. **E9 — `specialUse` Foreground Service Only:** `BabyCamMonitorService` must use `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` only (never `mediaPlayback`).
10. **R2 — Host/APK Binary Isolation:** Never bundle `ffmpeg`, `mediamtx`, `libvlc`, or other host-only/GPL binaries into Debug or Release APKs. Document any third-party open-source code in `docs/OPEN_SOURCE_ATTRIBUTIONS.md`.

---

## 4. License & SPDX Copyright Headers

- This repository is licensed under the **MIT License** (`LICENSE`).
- Every new project-authored source, Gradle, XML, shell, Python, YAML, Dockerfile, or ProGuard file must include an SPDX copyright header at the top (immediately after any shebang, `<?xml ...?>`, `<!DOCTYPE html>`, or `# syntax=...` directive):
  - Kotlin / Gradle `.kts`:
    ```kotlin
    /*
     * Copyright (c) 2026 Hugo Drumond Jacob
     * SPDX-License-Identifier: MIT
     */
    ```
  - Shell / Python / YAML / Dockerfile / `.pro` / `.toml` / `.properties`:
    ```bash
    # Copyright (c) 2026 Hugo Drumond Jacob
    # SPDX-License-Identifier: MIT
    ```
  - XML / HTML:
    ```xml
    <!--
      Copyright (c) 2026 Hugo Drumond Jacob
      SPDX-License-Identifier: MIT
    -->
    ```
- Do not overwrite third-party Gradle wrapper files (`gradlew`, `gradlew.bat`, `gradle/wrapper/*`).

---

## 5. Mandatory Local Verification Before Pushing to a PR

> **MANDATORY RULE:** Always run the tests and verification checks **locally** and confirm they pass **before** running `git push` to open or update a Pull Request. Never push untested commits and rely on GitHub Actions CI to catch compilation, test, lint, Roborazzi, or APK isolation failures.

Before every `git push` to a PR branch:

1. **Always run the full local Gradle test, visual, lint, and APK suite** (or the Docker `test-runner` for Linux parity with CI):

```bash
# Unit, Robolectric, Roborazzi golden checks, Lint, and Debug + Release APKs
./gradlew :core:model:test :core:alerts:test :core:onvif:test \
  testDebugUnitTest verifyRoborazziDebug lintDebug assembleDebug assembleRelease --console=plain

# R2 APK isolation check on both Debug and Release APKs
./tools/verify_apk_isolation.sh
```

2. **When touching streaming, ONVIF, alert/wake flows, navigation, UI, or E2E/Docker tooling**, also run the local E2E emulator suite (and/or Dockerized `test-runner`):

```bash
# Dockerized verification (matches GitHub Actions CI)
docker compose -f docker/docker-compose.yml run --rm test-runner

# Full E2E emulator harness (native macOS AVD or Docker --profile e2e-kvm on Linux)
./tools/e2e/run_e2e_emulator.sh
```

- If a specific check genuinely cannot be run in the local environment (for example, no Android emulator or `/dev/kvm` available), explicitly state which local check was skipped and why in the PR description.
- Keep both **Debug** and **Release** APK builds green in `.github/workflows/ci.yml`.
- If you intentionally change UI layout/styling and Roborazzi fails, re-record goldens (`./gradlew :app:recordRoborazziDebug`) and inspect the visual diffs before committing and pushing.

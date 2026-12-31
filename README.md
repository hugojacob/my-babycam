# BabyCam

[![BabyCam CI](https://github.com/hugojacob/my-babycam/actions/workflows/ci.yml/badge.svg)](https://github.com/hugojacob/my-babycam/actions/workflows/ci.yml)

A **100% local-LAN Android 15+ baby monitor app** that turns a dedicated Android phone into an always-ready monitor for ONVIF IP cameras (tested against TP-Link Tapo C200).

BabyCam streams live RTSP video and audio directly over your home Wi-Fi, wakes the screen automatically when the Tapo app raises a **Baby Cry** notification (or optional local ONVIF camera motion) during your configured per-camera schedules, and lets Android naturally put the screen back to sleep afterward.

---

## Features

- **Direct Local ONVIF & RTSP Streaming**
  - Connects directly to cameras on your local Wi-Fi (RFC 1918 IPv4 only — zero cloud backend, zero telemetry).
  - Supports **Live Full-Screen** (with HD/SD stream switching, local JPEG snapshots, and MP4 recording) and **Live Split-Screen** for monitoring multiple cameras simultaneously with single-camera audio focus.
  - Built-in **G.711 (μ-law / A-law) + AAC** audio support and automatic H.264/RTSP stream handling tailored for Tapo C200 cameras.
- **Automatic Screen Wake-Up on Baby Cry & Motion**
  - Watches notifications posted by the Tapo app (`com.tplink.iot`) via a **read-only** `NotificationListenerService` (never dismisses or modifies Tapo's notifications).
  - Optional local **ONVIF PullPoint** motion alert support directly over LAN.
  - Includes a **1-Tap Notification Text Picker** inside the Alert Log so you can teach BabyCam your camera names and cry phrases in any language.
- **Per-Camera Multi-Window Schedules**
  - Configure multiple independent schedules per camera (days of the week, overnight wraparound windows like `20:30 → 07:00`, or all-day schedules).
  - Visual **7-day × 24-hour coverage strip** shows active Cry and Motion windows at a glance along with a live `"Now"` indicator.
- **Pan / Tilt PTZ Controls**
  - Expandable on-screen pan/tilt joystick/D-pad with dead-man auto-stop safety (pan/tilt only; no preset or patrol mutations).
- **OS-Native Power & Display Behavior**
  - Leaves Android in charge of screen sleep timeout, brightness, and media volume — no `FLAG_KEEP_SCREEN_ON`, no custom wake countdown timers, no extra alert chimes, and zero background audio while the screen is off.
- **Local Encrypted Backup & Restore**
  - Export and import cameras and schedules to a local file via Android's Storage Access Framework, with optional passphrase-encrypted camera credentials (PBKDF2 + AES-GCM).

---

## Screenshots

| Live Full-Screen & PTZ | Live Split-Screen | Cameras |
| :---: | :---: | :---: |
| <img src="docs/screenshots/live-fullscreen.png" alt="Live Full-Screen with expanded Pan/Tilt controls" width="240" /> | <img src="docs/screenshots/live-split.png" alt="Live Split-Screen with 3 cameras and Baby Cry alert" width="240" /> | <img src="docs/screenshots/cameras.png" alt="Cameras management list" width="240" /> |

| Schedules & Weekly Strip | Alert Log & 1-Tap Picker | Settings & Backup |
| :---: | :---: | :---: |
| <img src="docs/screenshots/schedules.png" alt="Per-camera schedules with 7-day coverage strip" width="240" /> | <img src="docs/screenshots/alert-log.png" alt="Recent Alert Log with 1-tap Tapo notification picker" width="240" /> | <img src="docs/screenshots/settings.png" alt="Global settings and local backup" width="240" /> |

---

## Requirements & Device Setup

- **Android 15+ (`minSdk = 35`)** — designed for a dedicated wall/standby phone (e.g., Pixel 3 running LineageOS 22.1+) plugged into a wired USB-C charger with no lockscreen PIN/pattern.
- **ONVIF-capable IP cameras** on the same local Wi-Fi network (for Tapo C200: enable **Camera Account** under *Device Settings → Advanced Settings → Camera Account* in the Tapo app, and enable Baby Crying notifications if using cry wake-up).
- **First-run permissions** (guided inside the in-app **Setup Checklist**):
  1. Sideloaded on Android 15: open **App Info → ⋮ → Allow restricted settings** so Notification Access can be granted.
  2. Enable **Notification Access** for BabyCam (`Read Tapo cry notifications`).
  3. Grant **Display over other apps**, **Full-screen notifications**, **Notifications**, and **Unrestricted battery**.
  4. Ensure Developer Option **Stay awake** is **OFF** so Android's Display Screen Timeout turns the OLED screen off automatically after alerts.

---

## Project Structure

| Module | Responsibility |
|---|---|
| `:core:model` | Domain models, `LocalSubnetValidator` (RFC 1918 LAN enforcement), and log sanitization |
| `:core:alerts` | Schedule evaluator (overnight/DST-safe), Tapo notification matcher, and wake-alert state machine |
| `:core:onvif` | Pure-Kotlin ONVIF WS-Discovery, SOAP/WS-Security Digest auth, media profiles, pan/tilt PTZ, and PullPoint motion client |
| `:core:data` | Room database, Android Keystore2 AES-GCM credential vault, DataStore preferences, and encrypted local backup/restore |
| `:core:streaming` | Media3 RTSP multi-player manager, Tapo SDP sanitizer, G.711 fallback audio renderer, snapshots, and fragmented MP4 recording |
| `:app` | Material 3 Jetpack Compose UI, Jetpack Navigation 3, `BabyCamMonitorService` (`specialUse`), `TapoNotificationListenerService`, and wake launcher |

---

## Building & Testing

### Local Gradle

```bash
# Run all JVM unit, Robolectric, and Roborazzi visual regression tests
./gradlew :core:model:test :core:alerts:test :core:onvif:test testDebugUnitTest verifyRoborazziDebug

# Build signed Debug and Release APKs, run Lint, and verify R2 APK binary isolation
./gradlew lintDebug assembleDebug assembleRelease
./tools/verify_apk_isolation.sh

# Run full local end-to-end emulator harness (MediaMTX + FFmpeg + mock ONVIF server)
./tools/e2e/run_e2e_emulator.sh
```

### Dockerized Testing & CI

All testing infrastructure is packaged in [`docker/Dockerfile`](docker/Dockerfile) and [`docker/docker-compose.yml`](docker/docker-compose.yml):

```bash
# Build & verify unit, Robolectric, Roborazzi, JaCoCo, Lint, and Debug + Release APKs
docker compose -f docker/docker-compose.yml run --rm test-runner

# Start standalone 3-stream RTSP + mock ONVIF cameras for local emulator or device testing
docker compose -f docker/docker-compose.yml --profile mock up mock-cameras

# Run the full containerized E2E emulator suite on Linux hosts with /dev/kvm
docker compose -f docker/docker-compose.yml --profile e2e-kvm up \
  --abort-on-container-exit --exit-code-from e2e-runner-kvm
```

See [`docs/testing.md`](docs/testing.md) for full details on test layers, golden screenshots, and CI release signing secrets.

---

## License

BabyCam is licensed under the **MIT License** — see [`LICENSE`](LICENSE) for details. Third-party open-source attributions are listed in [`docs/OPEN_SOURCE_ATTRIBUTIONS.md`](docs/OPEN_SOURCE_ATTRIBUTIONS.md).

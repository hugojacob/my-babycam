# BabyCam Testing & Verification Architecture

BabyCam uses a multi-layered testing strategy across its 6 Gradle modules (`:core:model`, `:core:alerts`, `:core:onvif`, `:core:data`, `:core:streaming`, `:app`) plus a host-isolated end-to-end emulator harness under `tools/e2e/`.

---

## 1. Test Pyramid & Module Coverage

| Layer | Modules | Frameworks & Fakes | Key Behaviors Verified |
|---|---|---|---|
| **Pure-JVM Unit Tests** | `:core:model`, `:core:alerts`, `:core:onvif` | JUnit 5 (`5.11.4`), `kotlinx-coroutines-test`, Turbine (`1.2.1`), OkHttp `MockWebServer`, `kxml2` (`testImplementation` only), mock `MulticastSocket` | `LocalSubnetValidator` SSRF/IPv4-literal enforcement, `LogSanitizer` credential redaction, `ScheduleEvaluator` overnight/all-day/DST rules, `TapoNotificationMatcher` InboxStyle isolation & collision safety, `WakeAlertStateMachine` transitions, ONVIF WS-Discovery/SOAP/Digest/PTZ/`PullPoint` state machine against sanitized Tapo XML fixtures |
| **Robolectric Android Unit Tests** | `:core:data`, `:core:streaming`, `:app` | JUnit 4 (`4.13.2`), Robolectric (`4.16`), AndroidX Test, In-Memory Room, Turbine, `MockWebServer` | `AndroidKeystoreCredentialVault` AES-GCM AAD/corruption recovery, `ConfigBackupManager` PBKDF2+GCM export/import, `TapoSdpSanitizer`, `RtspUriSigner`, `G711FallbackAudioRenderer` ITU-T reference vectors, `RecordingTeeMediaSource` + `FragmentedMp4Muxer`, `AlertCoordinator`, `PtzController`, `BabyCamMonitorService` (`specialUse`), read-only `TapoNotificationListenerService` (E4), `DisplayMonitor`, `WakeLauncher`, Nav3 `SETTINGS_GUARD` sync, ViewModel unit tests |
| **Roborazzi Visual Regression Tests** | `:app` (`BabyCamScreenshotTests.kt`) | Roborazzi (`1.85.0`), Robolectric `@GraphicsMode(NATIVE)`, `DeviceConfigurationOverride` (`ForcedSize`, `FontScale`) | Golden screenshot verification across compact/medium/expanded sizes (`400x400`, `400x500`, `400x1000`, `610x400`, `610x500`, `610x1000`, `900x400`, `900x500`, `900x1000` dp), dark & light themes, `1.5f` font scale (`SchedulesScreen`), and 7-camera alert pinning (`LiveSplitScreen`). Golden PNGs live in `app/src/test/snapshots/` |
| **Compose `@Preview` Verification** | `:app` (`com.babycam.ui.mockups.*`) | `android` CLI (`android preview list` / `render`) | Stateless Mark 3 Compose previews verified across all screens without `NavDisplay` side effects |
| **On-Device / Emulator Instrumented Tests** | `:core:data`, `:core:streaming`, `:app` | AndroidX Test Runner, Compose UI Test (`ui-test-junit4`), UI Automator (`2.3.0`), `MediaExtractor`, MediaMTX + FFmpeg + `mock_onvif_server.py` | Real SQLite/Room DAO & `ON DELETE CASCADE` constraints (`core/data/src/androidTest/kotlin/com/babycam/core/data/RoomDatabaseInstrumentedTest.kt`), real Android Keystore2 encryption, Compose UI interaction tests (`BabyCamUiTests`), UI Automator `UiDevice` launch/Settings/Back journey (`BabyCamUiDeviceE2eTest`), local UDP multicast WS-Discovery, live ONVIF Probe/PTZ/`PullPoint`, 3-stream concurrent Media3 RTSP playback + JPEG snapshot + `FragmentedMp4Muxer` MP4 recording (`BabyCamE2eTest`) |
| **Emulator Shell (`adb`) System Checks** | `:app` (`tools/e2e/run_e2e_emulator.sh`) | `adb` (`dumpsys power`, `window`, `media.audio_flinger`, `activity services`, `deviceidle`), `uiautomator dump`, `am broadcast` (`DUMP`-guarded `DebugAlertTestReceiver`) | Wake from `KEYCODE_SLEEP` & Doze (`deviceidle force-idle`), `ACTION_MY_PACKAGE_REPLACED` FGS recovery (`adb install -r`), natural Android idle sleep (`screen_off_timeout=15000`, `stay_on_while_plugged_in=0`), multi-camera `ALERT_SPLIT_MULTI`, E5 (no `FLAG_KEEP_SCREEN_ON`), E6 (brightness/volume unchanged), E8 (0 `AudioFlinger` tracks when asleep), E9 (`specialUse` FGS) |

---

## 2. Canonical Test & Verification Commands

Run all commands from the repository root (`/Users/hugodj/work/babycam`):

```bash
# 1. Pure-JVM + Debug Android Robolectric unit tests (including Roborazzi golden checks)
./gradlew :core:model:test :core:alerts:test :core:onvif:test testDebugUnitTest --console=plain

# 2. Verify Roborazzi screenshots explicitly (or re-record golden PNGs after intentional UI changes)
./gradlew :app:verifyRoborazziDebug --console=plain
./gradlew :app:recordRoborazziDebug --console=plain

# 3. Merged JaCoCo code coverage report across all 6 modules
#    Outputs XML/HTML under build/reports/jacoco/jacocoMergedReport/
./gradlew jacocoMergedReport --console=plain

# 4. Android Lint & Debug APK assembly
./gradlew lintDebug assembleDebug --console=plain

# 5. Build Debug + Release APKs & verify zero GPL / host-only binaries leaked into either APK (R2)
./gradlew assembleDebug assembleRelease --console=plain
for apk in app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/release/app-release.apk; do
  unzip -l "$apk" | grep -E "ffmpeg|mediamtx|libvlc" && exit 1 || true
done

# 6. Full End-to-End Emulator Harness (MediaMTX v1.23.0 + FFmpeg 9.0.2 + mock_onvif_server.py
#    + connectedDebugAndroidTest across :core:data, :core:streaming, :app + adb system assertions)
./tools/e2e/run_e2e_emulator.sh

# 7. Compose @Preview discovery & rendering
/opt/homebrew/bin/android preview list --format=json 'gradle://.?:app@debug'
```

---

## 3. Dockerized Testing & GitHub Actions CI (Option A)

All testing infrastructure is containerized in `docker/Dockerfile` (3 multi-stage targets: `mock-cameras`, `test-runner`, `emulator-kvm`) and orchestrated via `docker/docker-compose.yml`:

```bash
# Unit, Robolectric, Roborazzi, JaCoCo, Lint & signed Debug + Release APKs (macOS & Linux)
docker compose -f docker/docker-compose.yml run --rm test-runner

# Standalone 3-stream RTSP + mock ONVIF cameras (for native macOS AVD or physical Pixel 3)
docker compose -f docker/docker-compose.yml --profile mock up mock-cameras

# Full E2E on macOS (Dockerized mock cameras + test runner -> native macOS AVD on host.docker.internal:5555)
docker compose -f docker/docker-compose.yml --profile e2e-macos run --rm e2e-runner-macos

# Full 100% Dockerized E2E on Linux /dev/kvm hosts & GitHub Actions CI
docker compose -f docker/docker-compose.yml --profile e2e-kvm up \
  --abort-on-container-exit --exit-code-from e2e-runner-kvm
```

> **Podman on macOS (Apple Silicon):** Replace `docker compose` with `podman compose`. `mock-cameras` runs natively on `arm64`, while `test-runner` uses `linux/amd64` (required by Google's Linux Android SDK `adb`/`aapt2` binaries). If a local Android emulator already occupies `:8554` for gRPC, pass `MOCK_RTSP_HOST_PORT=18554`. For full local `test-runner` runs (including Robolectric/Roborazzi), allocating 6–8 GiB RAM to `podman-machine-default` is recommended (`run_unit_and_build.sh` automatically caps Gradle/Kotlin heap when container RAM is under 6 GiB).

### GitHub Actions CI (`.github/workflows/ci.yml`)
- **`build-and-test`**: Runs `test-runner` in Docker, verifies unit/Robolectric/Roborazzi/JaCoCo/Lint, builds & checks R2 isolation on **both** `babycam-debug.apk` and `babycam-release.apk`, and uploads them as workflow artifacts (`babycam-apks`).
- **`e2e-emulator`**: Runs Option A (`--profile e2e-kvm`) on `ubuntu-latest` with `/dev/kvm`, executing all 19 `connectedDebugAndroidTest` tests plus all `adb` wake/sleep/E5–E9 assertions.
- **Optional Release Keystore Secrets**: Set `BABYCAM_RELEASE_KEYSTORE_BASE64`, `BABYCAM_RELEASE_STORE_PASSWORD`, `BABYCAM_RELEASE_KEY_ALIAS`, and `BABYCAM_RELEASE_KEY_PASSWORD` in GitHub Repository Secrets to sign `babycam-release.apk` with a persistent release key. When omitted, `release` falls back to debug signing while remaining `debuggable=false` with zero debug-only components.

---

## 4. Golden Screenshots & Instrumented Test Artifacts

- **Roborazzi Golden Snapshots**: `app/src/test/snapshots/*.png` (13 golden PNGs covering size matrix, font-scale `1.5f`, split-screen alert pinning, light/dark settings & setup checklist).
- **Room SQLite Instrumented Tests**: `core/data/src/androidTest/kotlin/com/babycam/core/data/RoomDatabaseInstrumentedTest.kt` (verifies real Android SQLite foreign-key cascade deletion and alert log bounds/ordering).
- **Debug-Only Wake Test Receiver**: `app/src/debug/kotlin/com/babycam/service/DebugAlertTestReceiver.kt` (compiled strictly in the `debug` source set, dynamically registered only when `FLAG_DEBUGGABLE != 0` with `Manifest.permission.DUMP`, and enforces `SHELL_UID` / `ROOT_UID` / `myUid()` caller checks).
- **Host-Only E2E Harness**: `tools/e2e/mock_onvif_server.py`, `tools/e2e/mediamtx.yml`, and `tools/e2e/run_e2e_emulator.sh` communicate with the Android emulator over QEMU SLIRP host alias `10.0.2.2` (`:8088` ONVIF SOAP, `:8554` RTSP).

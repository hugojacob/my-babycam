#!/usr/bin/env bash
# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
cd "$REPO_ROOT"

resolve_bin() {
  local name="$1"
  shift
  local found
  if found="$(command -v "$name" 2>/dev/null)"; then
    echo "$found"
    return 0
  fi
  for candidate in "$@"; do
    if [[ -x "$candidate" ]]; then
      echo "$candidate"
      return 0
    fi
  done
  echo "ERROR: Required binary '$name' not found in PATH or fallback locations." >&2
  exit 1
}

resolve_bin_prefer_first() {
  local name="$1"
  shift
  for candidate in "$@"; do
    if [[ -n "$candidate" && -x "$candidate" ]]; then
      echo "$candidate"
      return 0
    fi
  done
  local found
  if found="$(command -v "$name" 2>/dev/null)"; then
    echo "$found"
    return 0
  fi
  echo "ERROR: Required binary '$name' not found in fallback locations or PATH." >&2
  exit 1
}

ANDROID_SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/Users/hugodj/Library/Android/sdk}}"
if [[ -d "$ANDROID_SDK_DIR" ]]; then
  export ANDROID_SDK_ROOT="$ANDROID_SDK_DIR"
  export ANDROID_HOME="$ANDROID_SDK_DIR"
  export PATH="$ANDROID_SDK_DIR/platform-tools:$ANDROID_SDK_DIR/emulator:$PATH"
fi

EXTERNAL_MOCK_CAMERAS="${EXTERNAL_MOCK_CAMERAS:-0}"
EXTERNAL_EMULATOR="${EXTERNAL_EMULATOR:-0}"
MOCK_ONVIF_HOST="${MOCK_ONVIF_HOST:-127.0.0.1}"
ADB_CONNECT_TARGET="${ADB_CONNECT_TARGET:-}"

PYTHON3_BIN="$(resolve_bin python3 /opt/homebrew/bin/python3 /usr/bin/python3)"
ADB_BIN="$(resolve_bin_prefer_first adb "$ANDROID_SDK_DIR/platform-tools/adb" /opt/homebrew/bin/adb)"

MEDIAMTX_BIN=""
FFMPEG_BIN=""
FFPROBE_BIN=""
EMULATOR_BIN=""
if [[ "$EXTERNAL_MOCK_CAMERAS" != "1" ]]; then
  MEDIAMTX_BIN="$(resolve_bin mediamtx /opt/homebrew/bin/mediamtx /usr/local/bin/mediamtx)"
  FFMPEG_BIN="$(resolve_bin ffmpeg /opt/homebrew/bin/ffmpeg /usr/local/bin/ffmpeg)"
  FFPROBE_BIN="$(resolve_bin ffprobe /opt/homebrew/bin/ffprobe /usr/local/bin/ffprobe)"
fi
if [[ "$EXTERNAL_EMULATOR" != "1" ]]; then
  EMULATOR_BIN="$(resolve_bin_prefer_first emulator "$ANDROID_SDK_DIR/emulator/emulator")"
fi

AVD_NAME="${BABYCAM_AVD_NAME:-Medium_Phone_API_36.1}"
ONVIF_PORT="${MOCK_ONVIF_PORT:-8088}"
RTSP_PORT="${MOCK_ONVIF_RTSP_PORT:-8554}"

LOG_DIR="$(mktemp -d "${TMPDIR:-/tmp}/babycam_e2e.XXXXXX")"
MEDIAMTX_PID=""
FFMPEG_PIDS=()
MOCK_ONVIF_PID=""
EMULATOR_PID=""
LAUNCHED_EMULATOR=0
ADB_SERIAL=""
SCREEN_OFF_TIMEOUT_BEFORE=""

cleanup() {
  local exit_code=$?
  echo "[e2e] Cleaning up host processes..."
  if [[ -n "$ADB_SERIAL" ]]; then
    "$ADB_BIN" -s "$ADB_SERIAL" shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
    if [[ "$LAUNCHED_EMULATOR" -eq 0 && -n "$SCREEN_OFF_TIMEOUT_BEFORE" && "$SCREEN_OFF_TIMEOUT_BEFORE" =~ ^[0-9]+$ ]]; then
      "$ADB_BIN" -s "$ADB_SERIAL" shell settings put system screen_off_timeout "$SCREEN_OFF_TIMEOUT_BEFORE" >/dev/null 2>&1 || true
    fi
  fi
  for pid in "${FFMPEG_PIDS[@]:-}"; do
    if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
    fi
  done
  if [[ -n "$MEDIAMTX_PID" ]] && kill -0 "$MEDIAMTX_PID" 2>/dev/null; then
    kill "$MEDIAMTX_PID" 2>/dev/null || true
  fi
  if [[ -n "$MOCK_ONVIF_PID" ]] && kill -0 "$MOCK_ONVIF_PID" 2>/dev/null; then
    kill "$MOCK_ONVIF_PID" 2>/dev/null || true
  fi
  if [[ "$LAUNCHED_EMULATOR" -eq 1 && -n "$ADB_SERIAL" ]]; then
    "$ADB_BIN" -s "$ADB_SERIAL" emu kill >/dev/null 2>&1 || true
  fi
  if [[ "$LAUNCHED_EMULATOR" -eq 1 && -n "$EMULATOR_PID" ]] && kill -0 "$EMULATOR_PID" 2>/dev/null; then
    kill "$EMULATOR_PID" 2>/dev/null || true
  fi
  wait 2>/dev/null || true
  rm -rf "$LOG_DIR"
  exit "$exit_code"
}
trap cleanup EXIT INT TERM

adb_cmd() {
  if [[ -n "$ADB_SERIAL" ]]; then
    "$ADB_BIN" -s "$ADB_SERIAL" "$@"
  else
    "$ADB_BIN" "$@"
  fi
}

wait_for_tcp_port() {
  local host="$1"
  local port="$2"
  local timeout_s="$3"
  "$PYTHON3_BIN" - "$host" "$port" "$timeout_s" <<'PY'
import socket, sys, time
host, port, timeout_s = sys.argv[1], int(sys.argv[2]), float(sys.argv[3])
deadline = time.monotonic() + timeout_s
while time.monotonic() < deadline:
    try:
        with socket.create_connection((host, port), timeout=1.0):
            sys.exit(0)
    except OSError:
        time.sleep(0.25)
sys.stderr.write(f"Timeout waiting for {host}:{port}\n")
sys.exit(1)
PY
}

get_music_volume() {
  local out
  out="$(adb_cmd shell cmd media_session volume --stream 3 --get 2>/dev/null | tr -d '\r' || true)"
  if [[ "$out" =~ volume\ is\ ([0-9]+) ]]; then
    echo "${BASH_REMATCH[1]}"
    return 0
  fi
  adb_cmd shell dumpsys audio 2>/dev/null | tr -d '\r' | awk '
    /- STREAM_MUSIC:/ { in_music=1; next }
    in_music && /^- STREAM_/ { in_music=0 }
    in_music && /Current:/ { print $0; exit }
  '
}

echo "[e2e] Using binaries:"
echo "  mediamtx: ${MEDIAMTX_BIN:-<external>}"
echo "  ffmpeg:   ${FFMPEG_BIN:-<external>}"
echo "  python3:  $PYTHON3_BIN"
echo "  adb:      $ADB_BIN"
echo "  emulator: ${EMULATOR_BIN:-<external>}"
echo "  modes:    EXTERNAL_MOCK_CAMERAS=$EXTERNAL_MOCK_CAMERAS EXTERNAL_EMULATOR=$EXTERNAL_EMULATOR MOCK_ONVIF_HOST=$MOCK_ONVIF_HOST"

if [[ "$EXTERNAL_MOCK_CAMERAS" != "1" ]]; then
  # 1. Start MediaMTX on :$RTSP_PORT BEFORE booting emulator (emulator's default gRPC port is 8554)
  echo "[e2e] Starting MediaMTX on :${RTSP_PORT}..."
  MTX_RTSPADDRESS=":${RTSP_PORT}" "$MEDIAMTX_BIN" "$SCRIPT_DIR/mediamtx.yml" >"$LOG_DIR/mediamtx.log" 2>&1 &
  MEDIAMTX_PID=$!
  wait_for_tcp_port 127.0.0.1 "$RTSP_PORT" 15

  # 2. Publish 3 concurrent RTSP streams via FFmpeg
  echo "[e2e] Starting 3 concurrent FFmpeg RTSP publishers..."
  "$FFMPEG_BIN" -hide_banner -loglevel error -re \
    -f lavfi -i "testsrc=size=1280x720:rate=15" \
    -f lavfi -i "sine=frequency=440:sample_rate=8000" \
    -c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p -g 15 -keyint_min 15 \
    -c:a pcm_mulaw -ar 8000 -ac 1 \
    -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:${RTSP_PORT}/cam1_hd" \
    >"$LOG_DIR/ffmpeg_cam1_hd.log" 2>&1 &
  FFMPEG_PIDS+=($!)

  "$FFMPEG_BIN" -hide_banner -loglevel error -re \
    -f lavfi -i "testsrc=size=640x360:rate=15" \
    -f lavfi -i "sine=frequency=520:sample_rate=8000" \
    -c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p -g 15 -keyint_min 15 \
    -c:a pcm_mulaw -ar 8000 -ac 1 \
    -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:${RTSP_PORT}/cam1_sd" \
    >"$LOG_DIR/ffmpeg_cam1_sd.log" 2>&1 &
  FFMPEG_PIDS+=($!)

  "$FFMPEG_BIN" -hide_banner -loglevel error -re \
    -f lavfi -i "testsrc=size=640x360:rate=15" \
    -f lavfi -i "sine=frequency=660:sample_rate=16000" \
    -c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p -g 15 -keyint_min 15 \
    -c:a aac -ar 16000 -ac 1 \
    -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:${RTSP_PORT}/cam2_sd" \
    >"$LOG_DIR/ffmpeg_cam2_sd.log" 2>&1 &
  FFMPEG_PIDS+=($!)

  for stream_path in cam1_hd cam1_sd cam2_sd; do
    probe_ok=0
    for _ in $(seq 1 30); do
      if "$FFPROBE_BIN" -v error -rtsp_transport tcp -show_streams "rtsp://127.0.0.1:${RTSP_PORT}/${stream_path}" >/dev/null 2>&1; then
        probe_ok=1
        break
      fi
      sleep 0.5
    done
    if [[ "$probe_ok" -ne 1 ]]; then
      echo "ERROR: RTSP stream $stream_path failed to become ready" >&2
      cat "$LOG_DIR/mediamtx.log" >&2 || true
      exit 1
    fi
    echo "[e2e] RTSP stream ready: $stream_path"
  done
else
  echo "[e2e] Using external mock-cameras stack at ${MOCK_ONVIF_HOST} (ONVIF :${ONVIF_PORT}, RTSP :${RTSP_PORT})"
fi

# 3. Boot or attach Android emulator
if [[ -n "$ADB_CONNECT_TARGET" ]]; then
  echo "[e2e] Connecting ADB to external target: $ADB_CONNECT_TARGET"
  "$ADB_BIN" connect "$ADB_CONNECT_TARGET" || true
fi

if [[ -n "${ANDROID_SERIAL:-}" ]]; then
  EXISTING_DEVICE="$ANDROID_SERIAL"
else
  EXISTING_DEVICE="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device" && $1 ~ /^emulator-/ {print $1; exit}')"
  if [[ -z "$EXISTING_DEVICE" ]]; then
    EXISTING_DEVICE="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
  fi
fi
if [[ -z "$EXISTING_DEVICE" ]]; then
  if [[ "$EXTERNAL_EMULATOR" == "1" ]]; then
    echo "[e2e] Waiting for external emulator/device in 'adb devices'..."
    dev_deadline=$((SECONDS + 120))
    while true; do
      if [[ -n "$ADB_CONNECT_TARGET" ]]; then
        "$ADB_BIN" connect "$ADB_CONNECT_TARGET" >/dev/null 2>&1 || true
      fi
      ADB_SERIAL="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
      if [[ -n "$ADB_SERIAL" ]]; then
        break
      fi
      if (( SECONDS >= dev_deadline )); then
        echo "ERROR: Timed out waiting for external emulator in 'adb devices'" >&2
        "$ADB_BIN" devices >&2 || true
        exit 1
      fi
      sleep 2
    done
    echo "[e2e] Attached to external device: $ADB_SERIAL"
  else
    echo "[e2e] No connected device found. Booting AVD '$AVD_NAME' headless..."
    "$ADB_BIN" kill-server >/dev/null 2>&1 || true
    "$ADB_BIN" start-server >/dev/null
    "$EMULATOR_BIN" -avd "$AVD_NAME" -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot-save -grpc 8556 \
      >"$LOG_DIR/emulator.log" 2>&1 &
    EMULATOR_PID=$!
    LAUNCHED_EMULATOR=1

    dev_deadline=$((SECONDS + 120))
    while true; do
      ADB_SERIAL="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
      if [[ -n "$ADB_SERIAL" ]]; then
        break
      fi
      if ! kill -0 "$EMULATOR_PID" 2>/dev/null; then
        echo "ERROR: Emulator process exited early:" >&2
        tail -n 40 "$LOG_DIR/emulator.log" >&2 || true
        exit 1
      fi
      if (( SECONDS >= dev_deadline )); then
        echo "ERROR: Timed out waiting for emulator in 'adb devices'" >&2
        tail -n 40 "$LOG_DIR/emulator.log" >&2 || true
        exit 1
      fi
      sleep 1
    done
  fi
else
  ADB_SERIAL="$EXISTING_DEVICE"
  echo "[e2e] Reusing connected device: $ADB_SERIAL"
fi

echo "[e2e] Waiting for sys.boot_completed=1 on $ADB_SERIAL..."
boot_deadline=$((SECONDS + 180))
while true; do
  boot_val="$(adb_cmd shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  if [[ "$boot_val" == "1" ]]; then
    break
  fi
  if (( SECONDS >= boot_deadline )); then
    echo "ERROR: Timed out waiting for emulator boot" >&2
    exit 1
  fi
  sleep 2
done
adb_cmd shell input keyevent 82 >/dev/null 2>&1 || true
adb_cmd shell wm dismiss-keyguard >/dev/null 2>&1 || true
SCREEN_OFF_TIMEOUT_BEFORE="$(adb_cmd shell settings get system screen_off_timeout 2>/dev/null | tr -d '\r' || true)"

# 4. Start or verify Mock ONVIF Server on :8088
if [[ "$EXTERNAL_MOCK_CAMERAS" != "1" ]]; then
  echo "[e2e] Starting mock_onvif_server.py on 0.0.0.0:${ONVIF_PORT}..."
  "$PYTHON3_BIN" "$SCRIPT_DIR/mock_onvif_server.py" \
    --host 0.0.0.0 \
    --port "$ONVIF_PORT" \
    --advertised-host 10.0.2.2 \
    --rtsp-host 10.0.2.2 \
    --rtsp-port "$RTSP_PORT" \
    --verbose \
    >"$LOG_DIR/mock_onvif.log" 2>&1 &
  MOCK_ONVIF_PID=$!
fi
wait_for_tcp_port "$MOCK_ONVIF_HOST" "$ONVIF_PORT" 15
"$PYTHON3_BIN" -c "import urllib.request; assert urllib.request.urlopen('http://${MOCK_ONVIF_HOST}:${ONVIF_PORT}/healthz', timeout=2).status == 200"

# 5. Build debug APK and enforce deterministic R2 host-isolation check
echo "[e2e] Building debug APK & running R2 APK isolation check..."
./gradlew assembleDebug --console=plain
"$REPO_ROOT/tools/verify_apk_isolation.sh" app/build/outputs/apk/debug/app-debug.apk

# 6. Run Compose UI & E2E instrumentation tests
echo "[e2e] Running connectedDebugAndroidTest..."
ANDROID_SERIAL="$ADB_SERIAL" ./gradlew connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.e2eHostRequired=true \
  -Pandroid.testInstrumentationRunnerArguments.babycamRtspPort="$RTSP_PORT" \
  --console=plain

# 7. Install debug + androidTest APKs (connectedDebugAndroidTest uninstalls APKs on completion),
#    seed E2E camera/schedule, configure permissions & run adb E5/E6/E8/E9 wake/sleep verification
echo "[e2e] Installing debug & androidTest APKs on $ADB_SERIAL for adb wake/sleep verification..."
adb_cmd install -r -d app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb_cmd install -r -d app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null

adb_cmd shell pm grant com.babycam android.permission.POST_NOTIFICATIONS || true
adb_cmd shell appops set com.babycam SYSTEM_ALERT_WINDOW allow
adb_cmd shell appops set com.babycam USE_FULL_SCREEN_INTENT allow || true
adb_cmd shell cmd notification allow_listener com.babycam/com.babycam.service.TapoNotificationListenerService || true
adb_cmd shell dumpsys deviceidle whitelist +com.babycam >/dev/null 2>&1 || true
adb_cmd shell settings put global stay_on_while_plugged_in 0
adb_cmd shell settings put system screen_off_timeout 60000

echo "[e2e] Seeding persistent E2E camera & all-day schedule..."
adb_cmd shell am instrument -w \
  -e seedOnly true \
  -e babycamRtspPort "$RTSP_PORT" \
  -e class com.babycam.e2e.BabyCamE2eTest#seedPersistentCameraForE2eAdb \
  com.babycam.test/androidx.test.runner.AndroidJUnitRunner | tee "$LOG_DIR/seed_instrument.log"
grep -q "OK (1 test)" "$LOG_DIR/seed_instrument.log"

wait_for_monitor_awake() {
  local timeout_s="${1:-12}"
  local deadline=$((SECONDS + timeout_s))
  while (( SECONDS <= deadline )); do
    local power_dump act_dump
    power_dump="$(adb_cmd shell dumpsys power 2>/dev/null | tr -d '\r' || true)"
    act_dump="$(adb_cmd shell dumpsys activity activities 2>/dev/null | tr -d '\r' || true)"
    if grep -F "mWakefulness=Awake" >/dev/null <<< "$power_dump" && \
       grep -E "(topResumedActivity|ResumedActivity).*com\.babycam/\.MonitorActivity" >/dev/null <<< "$act_dump"; then
      return 0
    fi
    sleep 0.5
  done
  return 1
}

wait_for_screen_sleep() {
  adb_cmd shell input keyevent KEYCODE_SLEEP
  local deadline=$((SECONDS + 10))
  while (( SECONDS <= deadline )); do
    local power_dump
    power_dump="$(adb_cmd shell dumpsys power 2>/dev/null | tr -d '\r' || true)"
    if grep -E "mWakefulness=(Asleep|Dozing)" >/dev/null <<< "$power_dump"; then
      sleep 2
      return 0
    fi
    sleep 0.5
  done
  echo "ERROR: Screen did not enter Asleep/Dozing after KEYCODE_SLEEP" >&2
  return 1
}

assert_zero_babycam_audio_tracks() {
  local babycam_pid audio_dump active_babycam_tracks
  babycam_pid="$(adb_cmd shell pidof com.babycam 2>/dev/null | tr -d '\r' || true)"
  audio_dump="$(adb_cmd shell dumpsys media.audio_flinger 2>/dev/null | tr -d '\r' || true)"
  active_babycam_tracks="$("$PYTHON3_BIN" - "$audio_dump" "$babycam_pid" <<'PY'
import re, sys
dump, pid = sys.argv[1], sys.argv[2].strip()
hits = []
in_active_tracks = False
for line in dump.splitlines():
    stripped = line.strip()
    if re.match(r'^\d+ Tracks\b', stripped):
        in_active_tracks = stripped != "0 Tracks"
        continue
    if re.match(r'^\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}', stripped) or stripped.startswith("Output thread ") or stripped.startswith("Effect Chains"):
        in_active_tracks = False
        continue
    if in_active_tracks and ("com.babycam" in line or (pid and re.search(rf'\b{re.escape(pid)}\b', line))):
        if re.search(r'\bACTIVE\b|\byes\b', line, re.I):
            hits.append(stripped)
print("\n".join(hits))
PY
)"
  if [[ -n "$active_babycam_tracks" ]]; then
    echo "ERROR: E8 violation - active BabyCam audio track(s) found while screen is off:" >&2
    echo "$active_babycam_tracks" >&2
    exit 1
  fi
}

assert_monitor_service_running() {
  local timeout_s="${1:-10}"
  local deadline=$((SECONDS + timeout_s))
  local svc_dump=""
  while (( SECONDS <= deadline )); do
    svc_dump="$(adb_cmd shell dumpsys activity services com.babycam 2>/dev/null | tr -d '\r' || true)"
    if grep -F "BabyCamMonitorService" >/dev/null <<< "$svc_dump" && \
       grep -Ei "specialUse|0x40000000" >/dev/null <<< "$svc_dump"; then
      return 0
    fi
    sleep 0.5
  done
  echo "ERROR: E9 violation - BabyCamMonitorService not running with specialUse FGS type:" >&2
  echo "$svc_dump" >&2
  exit 1
}

BRIGHTNESS_BEFORE="$(adb_cmd shell settings get system screen_brightness | tr -d '\r')"
VOLUME_BEFORE="$(get_music_volume)"
echo "[e2e] Baseline SCREEN_BRIGHTNESS=$BRIGHTNESS_BEFORE, STREAM_MUSIC=$VOLUME_BEFORE"

# Start MonitorActivity once so BabyCamApplication & BabyCamMonitorService initialize with seeded DB
adb_cmd shell am start -W -n com.babycam/.MonitorActivity >/dev/null
sleep 3

# Sleep screen and verify Display OFF + teardown
echo "[e2e] Putting screen to sleep (KEYCODE_SLEEP)..."
wait_for_screen_sleep

# Trigger debug Tapo baby-cry wake broadcast (double-quoted for device sh -c word splitting)
echo "[e2e] Triggering debug Tapo alert wake (INJECT_TAPO_ALERT)..."
adb_cmd shell "am broadcast -p com.babycam -a com.babycam.debug.INJECT_TAPO_ALERT --es title 'Tapo' --es text 'Nursery: Baby crying detected'" >/dev/null

if ! wait_for_monitor_awake 12; then
  echo "ERROR: MonitorActivity did not wake/resume after INJECT_TAPO_ALERT" >&2
  adb_cmd shell dumpsys power | grep -E "mWakefulness|Display Power" >&2 || true
  adb_cmd shell dumpsys activity activities | grep -E "ResumedActivity|com\.babycam" >&2 || true
  exit 1
fi
echo "[e2e] MonitorActivity woke and resumed cleanly."

# E5: Verify MonitorActivity window has NO FLAG_KEEP_SCREEN_ON
win_dump="$(adb_cmd shell dumpsys window windows 2>/dev/null | tr -d '\r' || true)"
babycam_win="$(awk '/Window #.*com\.babycam\/\.MonitorActivity/{flag=1} flag{print; if (/^  Window #/ && !/com\.babycam\/\.MonitorActivity/) flag=0}' <<< "$win_dump")"
if grep -F "FLAG_KEEP_SCREEN_ON" >/dev/null <<< "$babycam_win"; then
  echo "ERROR: E5 violation - FLAG_KEEP_SCREEN_ON detected on MonitorActivity!" >&2
  echo "$babycam_win" >&2
  exit 1
fi
echo "[e2e] E5 check PASSED (no FLAG_KEEP_SCREEN_ON on MonitorActivity)."

# E6: Verify SCREEN_BRIGHTNESS and STREAM_MUSIC volume unchanged
BRIGHTNESS_AFTER="$(adb_cmd shell settings get system screen_brightness | tr -d '\r')"
VOLUME_AFTER="$(get_music_volume)"
if [[ "$BRIGHTNESS_BEFORE" != "$BRIGHTNESS_AFTER" ]]; then
  echo "ERROR: E6 violation - SCREEN_BRIGHTNESS mutated ($BRIGHTNESS_BEFORE -> $BRIGHTNESS_AFTER)" >&2
  exit 1
fi
if [[ "$VOLUME_BEFORE" != "$VOLUME_AFTER" ]]; then
  echo "ERROR: E6 violation - STREAM_MUSIC volume mutated ($VOLUME_BEFORE -> $VOLUME_AFTER)" >&2
  exit 1
fi
echo "[e2e] E6 check PASSED (brightness=$BRIGHTNESS_AFTER, volume=$VOLUME_AFTER unchanged)."

# E8 & E9: Sleep screen, verify 0 BabyCam audio tracks in audio_flinger & BabyCamMonitorService still specialUse
echo "[e2e] Putting screen to sleep again for E8/E9 verification..."
wait_for_screen_sleep
assert_zero_babycam_audio_tracks
echo "[e2e] E8 check PASSED (0 active BabyCam audio tracks while screen is off)."
assert_monitor_service_running 5
echo "[e2e] E9 check PASSED (BabyCamMonitorService running with specialUse FGS type)."

# 7b. Verify MY_PACKAGE_REPLACED post-update FGS recovery via adb install -r
echo "[e2e] Verifying MY_PACKAGE_REPLACED post-update FGS recovery (adb install -r)..."
adb_cmd install -r -d app/build/outputs/apk/debug/app-debug.apk >/dev/null
assert_monitor_service_running 15
echo "[e2e] MY_PACKAGE_REPLACED FGS recovery check PASSED (BabyCamMonitorService running with specialUse)."

# 7c. Verify Doze wakeup latency under dumpsys deviceidle force-idle
echo "[e2e] Verifying Doze wakeup under 'dumpsys deviceidle force-idle'..."
wait_for_screen_sleep
adb_cmd shell dumpsys deviceidle force-idle >/dev/null 2>&1 || true
sleep 1
doze_start_ms="$("$PYTHON3_BIN" -c 'import time; print(int(time.monotonic() * 1000))')"
adb_cmd shell "am broadcast -p com.babycam -a com.babycam.debug.INJECT_TAPO_ALERT --es title 'Tapo' --es text 'Nursery: Baby crying detected'" >/dev/null
if ! wait_for_monitor_awake 12; then
  echo "ERROR: MonitorActivity failed to wake under Doze force-idle" >&2
  exit 1
fi
doze_end_ms="$("$PYTHON3_BIN" -c 'import time; print(int(time.monotonic() * 1000))')"
adb_cmd shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
echo "[e2e] Doze force-idle wake check PASSED in $((doze_end_ms - doze_start_ms)) ms."

# 7d. Verify natural Android idle sleep (screen_off_timeout 15000 + STAY_ON_WHILE_PLUGGED_IN=0)
echo "[e2e] Verifying natural Android idle sleep (screen_off_timeout=15000, stay_on_while_plugged_in=0)..."
adb_cmd shell settings put global stay_on_while_plugged_in 0
adb_cmd shell settings put system screen_off_timeout 15000
natural_sleep_ok=0
natural_deadline=$((SECONDS + 35))
while (( SECONDS <= natural_deadline )); do
  power_dump="$(adb_cmd shell dumpsys power 2>/dev/null | tr -d '\r' || true)"
  if grep -E "mWakefulness=(Asleep|Dozing)" >/dev/null <<< "$power_dump"; then
    natural_sleep_ok=1
    break
  fi
  sleep 1
done
if [[ "$natural_sleep_ok" -ne 1 ]]; then
  echo "ERROR: Display did not naturally sleep within 35s at screen_off_timeout=15000" >&2
  adb_cmd shell dumpsys power | grep -E "mWakefulness|Display Power|mUserActivityTimeoutOverrideFromWindowManager" >&2 || true
  exit 1
fi
sleep 2
act_after_natural="$(adb_cmd shell dumpsys activity activities 2>/dev/null | tr -d '\r' || true)"
if grep -E "(topResumedActivity|ResumedActivity).*com\.babycam/\.MonitorActivity" >/dev/null <<< "$act_after_natural"; then
  echo "ERROR: MonitorActivity still resumed after natural Android idle sleep!" >&2
  exit 1
fi
assert_zero_babycam_audio_tracks
echo "[e2e] Natural Android idle sleep check PASSED (MonitorActivity exited & 0 active BabyCam audio tracks)."

# Restore timeout and confirm clean re-wake after natural sleep
adb_cmd shell settings put system screen_off_timeout 60000
adb_cmd shell "am broadcast -p com.babycam -a com.babycam.debug.INJECT_TAPO_ALERT --es title 'Tapo' --es text 'Nursery: Baby crying detected'" >/dev/null
if ! wait_for_monitor_awake 12; then
  echo "ERROR: MonitorActivity failed to re-wake after natural idle sleep" >&2
  exit 1
fi
echo "[e2e] Post-natural-sleep re-wake check PASSED."

# 7e. Multi-camera ALERT_SPLIT_MULTI check (seed 2 cameras, alert cam-e2e-1 then cam-e2e-2)
echo "[e2e] Verifying multi-camera ALERT_SPLIT_MULTI transition..."
adb_cmd shell am instrument -w \
  -e seedOnly true \
  -e cameraCount 2 \
  -e class com.babycam.e2e.BabyCamE2eTest#seedPersistentCameraForE2eAdb \
  com.babycam.test/androidx.test.runner.AndroidJUnitRunner | tee "$LOG_DIR/seed_multi.log"
grep -F "OK (1 test)" >/dev/null <<< "$(cat "$LOG_DIR/seed_multi.log")"

adb_cmd shell am start -W -n com.babycam/.MonitorActivity >/dev/null
sleep 2
wait_for_screen_sleep

adb_cmd shell "am broadcast -p com.babycam -a com.babycam.debug.INJECT_TAPO_ALERT --es title 'Tapo' --es text 'Nursery: Baby crying detected'" >/dev/null
if ! wait_for_monitor_awake 12; then
  echo "ERROR: MonitorActivity did not wake on first camera alert in multi-cam test" >&2
  exit 1
fi
sleep 1
adb_cmd shell "am broadcast -p com.babycam -a com.babycam.debug.INJECT_TAPO_ALERT --es title 'Tapo' --es text 'Toddler: Baby crying detected'" >/dev/null
sleep 3

act_multi="$(adb_cmd shell dumpsys activity activities 2>/dev/null | tr -d '\r' || true)"
if ! grep -E "(topResumedActivity|ResumedActivity).*com\.babycam/\.MonitorActivity" >/dev/null <<< "$act_multi"; then
  echo "ERROR: MonitorActivity not resumed after second camera alert" >&2
  exit 1
fi
split_dump="$(adb_cmd shell "uiautomator dump /data/local/tmp/babycam_split_dump.xml >/dev/null && cat /data/local/tmp/babycam_split_dump.xml && rm -f /data/local/tmp/babycam_split_dump.xml" 2>/dev/null | tr -d '\r' || true)"
if ! grep -F "Split (2 Cameras)" >/dev/null <<< "$split_dump" || \
   ! grep -F "Nursery" >/dev/null <<< "$split_dump" || \
   ! grep -F "Toddler" >/dev/null <<< "$split_dump"; then
  echo "ERROR: ALERT_SPLIT_MULTI UI did not display 'Split (2 Cameras)' with both Nursery and Toddler tiles!" >&2
  echo "$split_dump" | head -c 2000 >&2 || true
  exit 1
fi
echo "[e2e] Multi-camera ALERT_SPLIT_MULTI check PASSED (Split 2 Cameras visible with Nursery + Toddler)."

# 8. Assert mock ONVIF server stats
echo "[e2e] Verifying mock ONVIF server stats..."
stats_json="$("$PYTHON3_BIN" -c "import urllib.request; print(urllib.request.urlopen('http://${MOCK_ONVIF_HOST}:${ONVIF_PORT}/_test/stats', timeout=3).read().decode())")"
echo "[e2e] ONVIF Stats: $stats_json"
"$PYTHON3_BIN" - "$stats_json" <<'PY'
import json, sys
stats = json.loads(sys.argv[1])
assert stats["preset_calls"] == 0, f"E2 violation: preset_calls={stats['preset_calls']}"
assert stats["jpeg_stream_uri_calls"] == 0, f"Tapo C200 regression: client requested JPEG profile_3 stream8 ({stats})"
assert stats["ptz_timeout_faults"] >= 1, f"Expected Tapo C200 <tptz:Timeout> fault + retry, got {stats}"
assert stats["continuous_move_calls"] >= 1, f"Expected continuous_move_calls >= 1, got {stats}"
assert stats["stop_calls"] >= 1, f"Expected stop_calls >= 1, got {stats}"
assert stats["loopback_wsa_to_verified"] >= 1, f"Expected Tapo 127.0.0.1 SubscriptionReference wsa:To preservation, got {stats}"
assert stats["motion_events_sent"] >= 1, f"Expected motion_events_sent >= 1, got {stats}"
print("[e2e] ONVIF stats assertions PASSED (including Tapo C200 quirks).")
PY

echo "[e2e] ALL E2E VERIFICATION CHECKS PASSED!"

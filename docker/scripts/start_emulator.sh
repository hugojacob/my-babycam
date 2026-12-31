#!/usr/bin/env bash
# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT
set -euo pipefail

AVD_NAME="${AVD_NAME:-BabyCam_API_36}"
RAM_MB="${EMULATOR_RAM_MB:-4096}"
CORES="${EMULATOR_CORES:-4}"

ACCEL_ARGS=()
if [[ ! -e /dev/kvm ]]; then
  if [[ "${ALLOW_NO_KVM:-0}" == "1" ]]; then
    echo "[emulator-kvm] WARNING: /dev/kvm not found; falling back to software emulation (-accel off)." >&2
    ACCEL_ARGS=(-no-accel)
  else
    echo "ERROR: /dev/kvm is not available in this container. Pass --device /dev/kvm on Linux KVM hosts, or use profile 'e2e-macos' on macOS." >&2
    exit 1
  fi
fi

adb start-server

echo "[emulator-kvm] Booting AVD '${AVD_NAME}' (RAM=${RAM_MB}MB, cores=${CORES}, gRPC=8556)..."
emulator \
  -avd "$AVD_NAME" \
  -no-window \
  -no-audio \
  -no-boot-anim \
  -gpu swiftshader_indirect \
  -no-snapshot-save \
  -wipe-data \
  -memory "$RAM_MB" \
  -cores "$CORES" \
  -grpc 8556 \
  "${ACCEL_ARGS[@]}" &
EMULATOR_PID=$!

cleanup() {
  echo "[emulator-kvm] Stopping emulator..."
  adb emu kill >/dev/null 2>&1 || true
  if kill -0 "$EMULATOR_PID" 2>/dev/null; then
    kill "$EMULATOR_PID" 2>/dev/null || true
  fi
  wait 2>/dev/null || true
}
trap cleanup EXIT INT TERM

# Wait for boot completion in background and disable UI animations for deterministic tests
(
  adb wait-for-device
  while [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" != "1" ]]; do
    sleep 2
  done
  adb shell settings put global window_animation_scale 0 || true
  adb shell settings put global transition_animation_scale 0 || true
  adb shell settings put global animator_duration_scale 0 || true
  adb shell input keyevent 82 >/dev/null 2>&1 || true
  adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
  echo "[emulator-kvm] AVD '${AVD_NAME}' boot completed and ready."
) &

wait "$EMULATOR_PID"

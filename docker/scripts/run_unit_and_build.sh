#!/usr/bin/env bash
# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT
set -euo pipefail

cd /workspace

MEM_KB="$(awk '/MemTotal:/ {print $2}' /proc/meminfo 2>/dev/null || echo 0)"
GRADLE_EXTRA_ARGS=()
if [[ "$MEM_KB" -gt 0 && "$MEM_KB" -lt 6291456 ]]; then
  echo "[test-runner] Detected constrained container RAM ($((MEM_KB / 1024)) MiB); capping Gradle/Kotlin heap to avoid OOM."
  GRADLE_EXTRA_ARGS+=(
    "-Dorg.gradle.jvmargs=-Xmx1280m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8"
    "-Dkotlin.daemon.jvm.options=-Xmx768m"
    "--max-workers=2"
  )
fi

echo "[test-runner] Running JVM unit tests, Robolectric, Roborazzi, JaCoCo, Lint, and Debug + Release APK builds..."
./gradlew \
  "${GRADLE_EXTRA_ARGS[@]}" \
  :core:model:test \
  :core:alerts:test \
  :core:onvif:test \
  testDebugUnitTest \
  verifyRoborazziDebug \
  jacocoMergedReport \
  lintDebug \
  assembleDebug \
  assembleRelease \
  --console=plain

DEBUG_APK="app/build/outputs/apk/debug/app-debug.apk"
RELEASE_APK="app/build/outputs/apk/release/app-release.apk"

for apk in "$DEBUG_APK" "$RELEASE_APK"; do
  if [[ ! -f "$apk" ]]; then
    echo "ERROR: Expected APK not found: $apk" >&2
    exit 1
  fi
  if unzip -l "$apk" | grep -E "ffmpeg|mediamtx|libvlc"; then
    echo "ERROR: R2 violation — host-only or GPL binary found inside $apk!" >&2
    exit 1
  fi
  if command -v apksigner >/dev/null 2>&1 || [[ -x "${ANDROID_SDK_ROOT:-}/build-tools/36.0.0/apksigner" ]]; then
    APKSIGNER_BIN="$(command -v apksigner 2>/dev/null || echo "${ANDROID_SDK_ROOT}/build-tools/36.0.0/apksigner")"
    "$APKSIGNER_BIN" verify --print-certs "$apk" >/dev/null
  fi
  echo "[test-runner] Verified APK (signed & R2 clean): $apk ($(stat -c%s "$apk" 2>/dev/null || stat -f%z "$apk") bytes)"
done

echo "[test-runner] ALL UNIT, VISUAL, LINT, AND APK CHECKS PASSED!"

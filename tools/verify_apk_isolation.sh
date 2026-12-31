#!/usr/bin/env bash
# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT
#
# Deterministic R2 host/GPL binary isolation check for BabyCam APKs.
# Verifies that target APK(s) exist, are valid ZIP archives, and contain zero
# host-only or GPL binaries/libraries (ffmpeg, mediamtx, libvlc, libav*, libx264/265).
#
# Usage:
#   ./tools/verify_apk_isolation.sh                     # Checks both Debug and Release APKs
#   ./tools/verify_apk_isolation.sh path/to/app.apk ... # Checks explicit APK path(s)

set -euo pipefail
export LC_ALL=C

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

FORBIDDEN_REGEX='(ffmpeg|mediamtx|libvlc|libavcodec|libavformat|libavutil|libswscale|libswresample|libx264|libx265)'

if ! command -v unzip >/dev/null 2>&1; then
  echo "ERROR: 'unzip' is required to inspect APK contents." >&2
  exit 1
fi

APKS=()
if [[ "$#" -gt 0 ]]; then
  for arg in "$@"; do
    if [[ "$arg" = /* ]]; then
      APKS+=("$arg")
    else
      APKS+=("$REPO_ROOT/$arg")
    fi
  done
else
  APKS=(
    "$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
    "$REPO_ROOT/app/build/outputs/apk/release/app-release.apk"
  )
fi

for apk in "${APKS[@]}"; do
  if [[ ! -f "$apk" ]]; then
    echo "ERROR: Expected APK not found: $apk" >&2
    exit 1
  fi

  entries="$(unzip -Z1 "$apk")" || {
    echo "ERROR: Failed to read ZIP entries from APK: $apk" >&2
    exit 1
  }

  matches="$(printf '%s\n' "$entries" | grep -iE "$FORBIDDEN_REGEX" || true)"
  if [[ -n "$matches" ]]; then
    echo "ERROR: R2 isolation violation — forbidden host-only or GPL binary/library found in $apk:" >&2
    printf '%s\n' "$matches" >&2
    exit 1
  fi

  entry_count="$(printf '%s\n' "$entries" | wc -l | tr -d ' ')"
  size_bytes="$(stat -c%s "$apk" 2>/dev/null || stat -f%z "$apk")"
  echo "[r2-check] PASS: $apk (${entry_count} entries, ${size_bytes} bytes, 0 forbidden binaries)"
done

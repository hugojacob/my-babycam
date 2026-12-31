#!/usr/bin/env bash
# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT
set -euo pipefail

ONVIF_PORT="${MOCK_ONVIF_PORT:-8088}"
RTSP_PORT="${MOCK_ONVIF_RTSP_PORT:-8554}"
ADVERTISED_HOST="${MOCK_ONVIF_ADVERTISED_HOST:-10.0.2.2}"
RTSP_HOST="${MOCK_ONVIF_RTSP_HOST:-10.0.2.2}"

PIDS=()

cleanup() {
  local exit_code=$?
  echo "[mock-cameras] Shutting down processes..."
  for pid in "${PIDS[@]:-}"; do
    if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
    fi
  done
  wait 2>/dev/null || true
  exit "$exit_code"
}
trap cleanup EXIT INT TERM

wait_for_tcp() {
  local host="$1"
  local port="$2"
  local timeout_s="$3"
  python3 - "$host" "$port" "$timeout_s" <<'PY'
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

echo "[mock-cameras] Starting MediaMTX on :${RTSP_PORT}..."
mediamtx /opt/babycam-e2e/mediamtx.yml &
PIDS+=($!)
wait_for_tcp 127.0.0.1 "$RTSP_PORT" 15

start_ffmpeg_loop() {
  local name="$1"
  shift
  (
    while true; do
      ffmpeg "$@" || true
      echo "[mock-cameras] FFmpeg stream '${name}' exited; restarting in 1s..." >&2
      sleep 1
    done
  ) &
  PIDS+=($!)
}

echo "[mock-cameras] Starting 3 concurrent FFmpeg RTSP publishers..."
start_ffmpeg_loop cam1_hd \
  -hide_banner -loglevel error -re \
  -f lavfi -i "testsrc=size=1280x720:rate=15" \
  -f lavfi -i "sine=frequency=440:sample_rate=8000" \
  -c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p -g 15 -keyint_min 15 \
  -c:a pcm_mulaw -ar 8000 -ac 1 \
  -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:${RTSP_PORT}/cam1_hd"

start_ffmpeg_loop cam1_sd \
  -hide_banner -loglevel error -re \
  -f lavfi -i "testsrc=size=640x360:rate=15" \
  -f lavfi -i "sine=frequency=520:sample_rate=8000" \
  -c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p -g 15 -keyint_min 15 \
  -c:a pcm_mulaw -ar 8000 -ac 1 \
  -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:${RTSP_PORT}/cam1_sd"

start_ffmpeg_loop cam2_sd \
  -hide_banner -loglevel error -re \
  -f lavfi -i "testsrc=size=640x360:rate=15" \
  -f lavfi -i "sine=frequency=660:sample_rate=16000" \
  -c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p -g 15 -keyint_min 15 \
  -c:a aac -ar 16000 -ac 1 \
  -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:${RTSP_PORT}/cam2_sd"

for stream_path in cam1_hd cam1_sd cam2_sd; do
  ready=0
  for _ in $(seq 1 40); do
    if ffprobe -v error -rtsp_transport tcp -show_streams "rtsp://127.0.0.1:${RTSP_PORT}/${stream_path}" >/dev/null 2>&1; then
      ready=1
      break
    fi
    sleep 0.5
  done
  if [[ "$ready" -ne 1 ]]; then
    echo "ERROR: RTSP stream ${stream_path} failed to publish" >&2
    exit 1
  fi
  echo "[mock-cameras] RTSP stream ready: ${stream_path}"
done

echo "[mock-cameras] Starting mock_onvif_server.py on 0.0.0.0:${ONVIF_PORT} (advertised=${ADVERTISED_HOST}, rtsp=${RTSP_HOST}:${RTSP_PORT})..."
python3 /opt/babycam-e2e/mock_onvif_server.py \
  --host 0.0.0.0 \
  --port "$ONVIF_PORT" \
  --advertised-host "$ADVERTISED_HOST" \
  --rtsp-host "$RTSP_HOST" \
  --rtsp-port "$RTSP_PORT" \
  --verbose &
ONVIF_PID=$!
PIDS+=($ONVIF_PID)

wait "$ONVIF_PID"

# syntax=docker/dockerfile:1.7
# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT

# =============================================================================
# BabyCam Multi-Stage Testing Infrastructure Dockerfile (Option A)
#
# Targets:
#   - mock-cameras : MediaMTX v1.23.0 + FFmpeg + Python mock ONVIF server
#   - test-runner  : Temurin JDK 21 + Android SDK 36 (unit, Robolectric,
#                    Roborazzi, JaCoCo, Lint, Debug & Release APK builds, E2E runner)
#   - emulator-kvm : Headless Android API 36 AVD with KVM hardware acceleration
#                    (for Linux hosts & GitHub Actions ubuntu-latest)
# =============================================================================

# -----------------------------------------------------------------------------
# Stage 1: Official MediaMTX v1.23.0 binary (host/test-only, MIT)
# -----------------------------------------------------------------------------
FROM bluenviron/mediamtx:1.23.0 AS mediamtx-bin

# -----------------------------------------------------------------------------
# Stage 2: Mock Cameras (MediaMTX + 3x FFmpeg RTSP publishers + Mock ONVIF)
# -----------------------------------------------------------------------------
FROM debian:bookworm-slim AS mock-cameras

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    curl \
    ffmpeg \
    python3 \
    && rm -rf /var/lib/apt/lists/*

COPY --from=mediamtx-bin /mediamtx /usr/local/bin/mediamtx

WORKDIR /opt/babycam-e2e
COPY tools/e2e/mediamtx.yml /opt/babycam-e2e/mediamtx.yml
COPY tools/e2e/mock_onvif_server.py /opt/babycam-e2e/mock_onvif_server.py
COPY docker/scripts/start_mock_cameras.sh /opt/babycam-e2e/start_mock_cameras.sh
RUN chmod +x /opt/babycam-e2e/start_mock_cameras.sh

ENV MOCK_ONVIF_PORT=8088 \
    MOCK_ONVIF_RTSP_PORT=8554 \
    MOCK_ONVIF_ADVERTISED_HOST=10.0.2.2 \
    MOCK_ONVIF_RTSP_HOST=10.0.2.2

EXPOSE 8088/tcp 8554/tcp 8000/udp 8001/udp

HEALTHCHECK --interval=5s --timeout=5s --start-period=15s --retries=12 \
  CMD curl -fsS "http://127.0.0.1:${MOCK_ONVIF_PORT}/healthz" >/dev/null \
   && ffprobe -v error -rtsp_transport tcp -show_streams "rtsp://127.0.0.1:${MOCK_ONVIF_RTSP_PORT}/cam1_hd" >/dev/null 2>&1

ENTRYPOINT ["/opt/babycam-e2e/start_mock_cameras.sh"]

# -----------------------------------------------------------------------------
# Stage 3: Shared Android SDK + JDK 21 Base
# Google's Linux Android SDK build-tools (aapt2), platform-tools (adb), and
# Robolectric native runtime ship x86_64 ELF binaries, so pin linux/amd64
# (native on Linux CI, transparent qemu-x86_64/Rosetta on Apple Silicon Podman).
# -----------------------------------------------------------------------------
FROM --platform=linux/amd64 eclipse-temurin:21-jdk-jammy AS android-sdk-base

ARG ANDROID_CMDLINE_TOOLS_URL=https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
ARG COMPILE_SDK=36
ARG BUILD_TOOLS_VERSION=36.0.0

ENV ANDROID_SDK_ROOT=/opt/android-sdk \
    ANDROID_HOME=/opt/android-sdk \
    DEBIAN_FRONTEND=noninteractive

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    curl \
    fontconfig \
    fonts-dejavu-core \
    git \
    libgcc-s1 \
    libstdc++6 \
    python3 \
    unzip \
    zlib1g \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p "${ANDROID_SDK_ROOT}/cmdline-tools" \
    && curl -fsSL "${ANDROID_CMDLINE_TOOLS_URL}" -o /tmp/cmdline-tools.zip \
    && unzip -q /tmp/cmdline-tools.zip -d "${ANDROID_SDK_ROOT}/cmdline-tools" \
    && mv "${ANDROID_SDK_ROOT}/cmdline-tools/cmdline-tools" "${ANDROID_SDK_ROOT}/cmdline-tools/latest" \
    && rm -f /tmp/cmdline-tools.zip

ENV PATH="${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin:${ANDROID_SDK_ROOT}/platform-tools:${ANDROID_SDK_ROOT}/emulator:${PATH}"

RUN yes | sdkmanager --licenses >/dev/null \
    && sdkmanager --install \
      "platform-tools" \
      "build-tools;${BUILD_TOOLS_VERSION}" \
      "platforms;android-${COMPILE_SDK}"

# -----------------------------------------------------------------------------
# Stage 4: Gradle Test & APK Build Runner (Unit, Robolectric, Roborazzi, E2E)
# -----------------------------------------------------------------------------
FROM android-sdk-base AS test-runner

ENV GRADLE_USER_HOME=/root/.gradle \
    GRADLE_OPTS="-Dorg.gradle.daemon=false"

WORKDIR /workspace

CMD ["/workspace/docker/scripts/run_unit_and_build.sh"]

# -----------------------------------------------------------------------------
# Stage 5: Headless Android Emulator (Linux /dev/kvm & GitHub Actions CI)
# -----------------------------------------------------------------------------
FROM android-sdk-base AS emulator-kvm

ARG EMULATOR_API=36
ARG EMULATOR_TAG=google_apis
ARG EMULATOR_ABI=x86_64
ARG AVD_NAME=BabyCam_API_36

RUN apt-get update && apt-get install -y --no-install-recommends \
    iproute2 \
    kmod \
    libasound2 \
    libgl1 \
    libnss3 \
    libpulse0 \
    libxcomposite1 \
    libxcursor1 \
    libxi6 \
    libxkbfile1 \
    libxtst6 \
    procps \
    && rm -rf /var/lib/apt/lists/*

RUN yes | sdkmanager --licenses >/dev/null \
    && sdkmanager --install \
      "emulator" \
      "system-images;android-${EMULATOR_API};${EMULATOR_TAG};${EMULATOR_ABI}"

RUN (echo "no" | avdmanager create avd --force \
      --name "${AVD_NAME}" \
      --package "system-images;android-${EMULATOR_API};${EMULATOR_TAG};${EMULATOR_ABI}" \
      --device "pixel_3") \
 || (echo "no" | avdmanager create avd --force \
      --name "${AVD_NAME}" \
      --package "system-images;android-${EMULATOR_API};${EMULATOR_TAG};${EMULATOR_ABI}" \
      --device "pixel")

WORKDIR /opt/babycam-e2e
COPY docker/scripts/start_emulator.sh /opt/babycam-e2e/start_emulator.sh
RUN chmod +x /opt/babycam-e2e/start_emulator.sh

ENV AVD_NAME="${AVD_NAME}" \
    EMULATOR_RAM_MB=4096 \
    EMULATOR_CORES=4

HEALTHCHECK --interval=5s --timeout=5s --start-period=180s --retries=36 \
  CMD adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | grep -qx '1'

ENTRYPOINT ["/opt/babycam-e2e/start_emulator.sh"]

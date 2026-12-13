# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (c) 2026 Apadev
#
# Linux toolchain for the one step of the :mirror build that needs a POSIX host: OpenSSL's
# Configure + make for libcrypto.a. Windows hosts run it here (tools/build_openssl_docker.sh);
# Linux/macOS hosts and CI can run tools/build_openssl.sh directly. Everything else builds in
# Gradle with the SDK's NDK.
# ubuntu:24.04, pinned by its index digest (looked up 2026-12-13) so the toolchain is reproducible.
FROM ubuntu:24.04@sha256:168a88cc61bdd95c8f871e3903d4e0a525e340c2b28a70dadd6d1503ecc7c391
RUN apt-get update \
 && apt-get install -y --no-install-recommends make perl curl unzip ca-certificates \
 && rm -rf /var/lib/apt/lists/*
# android-ndk-r27 is NDK 27.0.12077973, the version mirror/build.gradle pins. The download is
# checked against the SHA-256 recorded at the first build (2026-12-12); a mismatch stops the
# build. The checksum stays in the image (/opt/ndk.zip.sha256) and the build script prints it.
ARG NDK=android-ndk-r27
ARG NDK_SHA256=2f17eb8bcbfdc40201c0b36e9a70826fcd2524ab7a2a235e2c71186c302da1dc
RUN curl -fsSL -o /tmp/ndk.zip "https://dl.google.com/android/repository/${NDK}-linux.zip" \
 && echo "${NDK_SHA256}  /tmp/ndk.zip" | sha256sum -c - \
 && sha256sum /tmp/ndk.zip > /opt/ndk.zip.sha256 \
 && unzip -q /tmp/ndk.zip -d /opt && rm /tmp/ndk.zip
ENV ANDROID_NDK_ROOT=/opt/android-ndk-r27

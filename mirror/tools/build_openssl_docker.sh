#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (c) 2026 Apadev
#
# Runs tools/build_openssl.sh in a Linux container (Windows hosts: OpenSSL's Configure/make
# need a POSIX toolchain). Run from Git Bash with Docker Desktop running:
#   mirror/tools/build_openssl_docker.sh [ABI...]
# The OpenSSL tree is copied into a named volume (fast, case-sensitive Linux FS); only
# prebuilt/<abi>/ comes back to the module.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
MODULE="$(cd "$HERE/.." && pwd)"
IMAGE=nimovo-tv-openssl-ndk:r27
docker build -t "$IMAGE" "$HERE/docker"
commit="$(git -C "$MODULE/third_party/openssl" rev-parse HEAD 2>/dev/null || echo unknown)"
MODULE_HOST="$(cygpath -w "$MODULE" 2>/dev/null || echo "$MODULE")"
# MSYS_NO_PATHCONV keeps Git Bash from rewriting the container paths.
MSYS_NO_PATHCONV=1 docker run --rm \
    -v "$MODULE_HOST:/module" \
    -v nimovo-tv-openssl-work:/work \
    -e PINNED_COMMIT="$commit" \
    "$IMAGE" bash -c '
      set -euo pipefail
      cat /opt/ndk.zip.sha256
      rm -rf /work/openssl && mkdir -p /work/openssl
      (cd /module/third_party/openssl && tar --exclude=.git -cf - .) | tar -xf - -C /work/openssl
      echo "$PINNED_COMMIT" > /work/openssl/.pinned_commit
      tr -d "\r" < /module/tools/build_openssl.sh > /work/build_openssl.sh
      OPENSSL_SRC=/work/openssl PREBUILT_DIR=/work/prebuilt WORK_DIR=/work/tmp \
        bash /work/build_openssl.sh "$@"
      for abi in /work/prebuilt/*/; do
        name="$(basename "$abi")"
        rm -rf "/module/prebuilt/$name" && mkdir -p /module/prebuilt
        cp -r "$abi" "/module/prebuilt/$name"
      done
    ' build "$@"
ls -l "$MODULE"/prebuilt/*/lib/libcrypto.a

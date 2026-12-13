#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Copyright (c) 2026 Apadev
# Derived from CastBay tools/build-openssl.sh (https://github.com/weenas/castbay @ b56aeed,
# GPL-3.0, (c) CastBay contributors): same trimmed libcrypto options, new paths, no Gradle hook.
#
# Builds OpenSSL's libcrypto (third_party/openssl, a 3.5 LTS tag: Apache-2.0, which GPL-3.0
# allows) as a static library for each Android ABI into
#   prebuilt/<abi>/lib/libcrypto.a  and  prebuilt/<abi>/include/openssl/*.h
# which src/main/cpp/CMakeLists.txt links. An ABI already built from the same OpenSSL commit,
# NDK and options is skipped. Needs a Linux or macOS host with perl and make; on Windows run
# tools/build_openssl_docker.sh, which runs this script in a container.
#
#   tools/build_openssl.sh [ABI...]      (default: armeabi-v7a arm64-v8a)
#
# Environment: ANDROID_NDK_ROOT (required), OPENSSL_SRC (default third_party/openssl),
# PREBUILT_DIR (default prebuilt), WORK_DIR (scratch build dir, default prebuilt/.build).
set -euo pipefail
MODULE="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${OPENSSL_SRC:-$MODULE/third_party/openssl}"
OUT="${PREBUILT_DIR:-$MODULE/prebuilt}"
WORK="${WORK_DIR:-$OUT/.build}"
API=24   # = minSdk of the app

if [[ ! -f "$SRC/Configure" ]]; then
  echo "OpenSSL sources missing at $SRC: run tools/fetch_third_party.sh" >&2
  exit 1
fi
NDK="${ANDROID_NDK_ROOT:?set ANDROID_NDK_ROOT}"
case "$(uname -s)" in
  Darwin) host=darwin-x86_64 ;;
  Linux) host=linux-x86_64 ;;
  *) echo "Unsupported build host $(uname -s): use tools/build_openssl_docker.sh" >&2; exit 1 ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$host/bin"
[[ -x "$TOOLCHAIN/clang" ]] || { echo "No NDK toolchain at $TOOLCHAIN" >&2; exit 1; }

# Only what UxPlay's lib/ needs from libcrypto (EVP, BN for SRP, Ed25519/X25519, AES, SHA-1/2,
# MD5 for digest auth, HMAC, RAND): no tools, tests, docs or modules, and none of the algorithms
# and protocols UxPlay does not use, which otherwise link in through the default provider.
OPTIONS=(no-shared no-module no-dso no-engine no-tests no-apps no-docs no-ui-console
  no-legacy no-comp no-quic no-srp no-cms no-ts no-ocsp no-ct no-srtp no-psk
  no-ec2m no-sm2 no-sm3 no-sm4 no-ml-dsa no-ml-kem no-slh-dsa
  no-whirlpool no-idea no-camellia no-seed no-aria no-rc2 no-rc4 no-rc5 no-md4 no-mdc2 no-bf no-cast)
CFLAGS_EXTRA="-ffunction-sections -fdata-sections"

version="$(cat "$SRC/VERSION.dat" | tr '\n' ' ')"
[[ -f "$SRC/.pinned_commit" ]] && version="$version $(cat "$SRC/.pinned_commit")"
stamp="openssl $version| ndk $(basename "$NDK") | api $API | ${OPTIONS[*]}"
jobs="$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)"

abis=("$@")
[[ ${#abis[@]} -gt 0 ]] || abis=(armeabi-v7a arm64-v8a)

for abi in "${abis[@]}"; do
  case "$abi" in
    armeabi-v7a) target=android-arm ;;
    arm64-v8a) target=android-arm64 ;;
    x86_64) target=android-x86_64 ;;
    x86) target=android-x86 ;;
    *) echo "Unknown ABI $abi" >&2; exit 1 ;;
  esac
  dest="$OUT/$abi"
  if [[ -f "$dest/stamp" && "$(cat "$dest/stamp")" == "$stamp" ]]; then
    echo "OpenSSL for $abi is up to date"
    continue
  fi
  echo "Building OpenSSL libcrypto for $abi ($stamp)"
  build="$WORK/build-$abi"
  rm -rf "$build" "$dest"
  mkdir -p "$build" "$dest/lib" "$dest/include/openssl"
  (
    cd "$build"
    export ANDROID_NDK_ROOT="$NDK" PATH="$TOOLCHAIN:$PATH"
    perl "$SRC/Configure" "$target" -D__ANDROID_API__=$API "${OPTIONS[@]}" $CFLAGS_EXTRA \
      > configure.log 2>&1 || { tail -30 configure.log >&2; exit 1; }
    { make -j"$jobs" build_generated && make -j"$jobs" libcrypto.a; } > make.log 2>&1 \
      || { tail -30 make.log >&2; exit 1; }
  )
  cp "$build/libcrypto.a" "$dest/lib/"
  # The public headers, then the ones the build generates (opensslv.h, configuration.h, ...).
  cp "$SRC"/include/openssl/*.h "$dest/include/openssl/"
  cp "$build"/include/openssl/*.h "$dest/include/openssl/"
  cp "$SRC/LICENSE.txt" "$dest/OPENSSL_LICENSE.txt"
  rm -rf "$build"
  echo "$stamp" > "$dest/stamp"
  ls -l "$dest/lib/libcrypto.a"
done

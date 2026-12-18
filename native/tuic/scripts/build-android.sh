#!/usr/bin/env bash
# Build libherotuic.so (c-shared, stripped) for all Android ABIs.
#
# Requirements:
#   - Go (GO_BIN, default: go from PATH)
#   - Android NDK r27c unpacked at $ANDROID_NDK_HOME
#     (official zip: https://dl.google.com/android/repository/android-ndk-r27c-linux.zip
#      SHA1 090e8083a715fdb1a3e402d0763c388abb03fb4e)
# API level 24 (= app minSdk; TUIC mode is not bound to the hev 29+ limit).
# 64-bit ABIs get 16 KB page-size alignment for Android 15+ devices.
set -euo pipefail

cd "$(dirname "$0")/.."
GO_BIN="${GO_BIN:-go}"
NDK="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to the unpacked NDK r27c}"
API="${API:-24}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"

build() {
    local abi="$1" goarch="$2" cc_target="$3" extra_ldflags="${4:-}"
    local out="libs/$abi/libherotuic.so"
    mkdir -p "libs/$abi"
    echo "== $abi (GOARCH=$goarch, API $API) =="
    CGO_ENABLED=1 GOOS=android GOARCH="$goarch" \
        CC="$TOOLCHAIN/${cc_target}${API}-clang" \
        "$GO_BIN" build -buildmode=c-shared -trimpath \
        -ldflags "-s -w -buildid= $extra_ldflags" \
        -o "$out" ./cabi
    rm -f "libs/$abi/libherotuic.h" # generated header; canonical one is include/herotuic.h
    "$TOOLCHAIN/llvm-strip" --strip-all "$out"
    ls -l "$out"
}

PAGE16='-extldflags=-Wl,-z,max-page-size=16384'
build arm64-v8a   arm64 aarch64-linux-android    "$PAGE16"
GOARM=7 build armeabi-v7a arm armv7a-linux-androideabi
build x86_64      amd64 x86_64-linux-android     "$PAGE16"
build x86         386   i686-linux-android

echo "Done. Sizes:"
du -h libs/*/libherotuic.so

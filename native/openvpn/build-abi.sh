#!/bin/bash
# Build libheroopenvpn.so for one ABI. Usage: build-abi.sh <abi>
set -euo pipefail
cd "$(dirname "$0")/.."
ABI="$1"
NDK="${NDK:-$PWD/../android-ndk-r27c}"
timeout 120 cmake -S glue/native -B "build/$ABI" -G "Unix Makefiles" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-24 \
  -DCMAKE_BUILD_TYPE=Release
timeout 900 cmake --build "build/$ABI" -j 4
mkdir -p "artifacts/jniLibs/$ABI"
cp "build/$ABI/libheroopenvpn.so" "artifacts/jniLibs/$ABI/libheroopenvpn.so"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" \
  "artifacts/jniLibs/$ABI/libheroopenvpn.so"
ls -lh "artifacts/jniLibs/$ABI/libheroopenvpn.so"

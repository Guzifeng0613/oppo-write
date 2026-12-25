#!/usr/bin/env bash
# 编译应用原生探针库 libgpuprobe.so（含 gpuprobe_core.c）与 libhardware.so 桩库
set -euo pipefail
cd "$(dirname "$0")/.."
NDK="${ANDROID_HOME:-/home/user/android-sdk}/ndk/${NDK_VERSION:-27.1.12297006}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CFLAGS="-shared -fPIC -O2 -std=c11 -Wall -Wl,-z,max-page-size=16384 -Wl,--no-undefined -I native"

build_abi() {
  local abi="$1" triple="$2"
  mkdir -p "app/src/main/jniLibs/$abi"
  "$BIN/${triple}29-clang" $CFLAGS native/hwstub.c -o "app/src/main/jniLibs/$abi/libhardware.so"
  "$BIN/${triple}29-clang" $CFLAGS native/gpuprobe.c native/gpuprobe_core.c -o "app/src/main/jniLibs/$abi/libgpuprobe.so" -llog -ldl
  echo "Built libhardware.so & libgpuprobe.so for $abi"
}

build_abi arm64-v8a aarch64-linux-android
build_abi x86_64 x86_64-linux-android

#!/usr/bin/env bash
# 构建腾讯混元本地推理桥接库 libhymtbridge.so（arm64-v8a，16KB 页对齐，静态链接 C++ STL）
# 用法：ANDROID_NDK_HOME=/path/to/ndk ./native/build_hymt_bridge.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-/home/user/android-sdk/ndk/28.2.13676358}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
JLIBS="$ROOT/app/src/main/jniLibs/arm64-v8a"

"$BIN/aarch64-linux-android29-clang++" -std=c++17 -O2 -fPIC -shared -fvisibility=hidden \
  -static-libstdc++ \
  -Wl,-z,max-page-size=16384 \
  -Wl,--allow-shlib-undefined \
  -Wl,-soname,libhymtbridge.so \
  "$ROOT/native/hymt_bridge.cpp" \
  -L"$JLIBS" -lllama -lggml -llog -ldl -lm \
  -o "$JLIBS/libhymtbridge.so"

echo "Built: $JLIBS/libhymtbridge.so"

#!/usr/bin/env bash
# 在本地 Linux 主机（x86_64）验证 gpuprobe_core.c 对 ICD GIPA 与 HMI HAL 两种入口的真实 dlopen 加载链路
set -euo pipefail
cd "$(dirname "$0")/../.."
NDK_INC="${ANDROID_HOME:-/home/user/android-sdk}/ndk/${NDK_VERSION:-27.1.12297006}/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include"
TMPD=$(mktemp -d)
trap 'rm -rf "$TMPD"' EXIT

gcc -shared -fPIC -O2 -DBUILD_ICD_MOCK -idirafter "$NDK_INC" native/tests/mock_drivers.c -o "$TMPD/libmock_icd.so"
gcc -shared -fPIC -O2 -idirafter "$NDK_INC" native/tests/mock_drivers.c -o "$TMPD/libmock_hmi.so"
gcc -O2 -std=gnu11 -idirafter "$NDK_INC" -I native native/tests/host_harness.c native/gpuprobe_core.c -ldl -o "$TMPD/harness"
"$TMPD/harness" "$TMPD/libmock_icd.so" "$TMPD/libmock_hmi.so"

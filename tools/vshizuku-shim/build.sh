#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
OUT="../../app/src/main/assets/vshizuku-shim"
mkdir -p "$OUT/arm64-v8a" "$OUT/armeabi-v7a"
COMMON=(-nostdlib -static -Os -fno-builtin -ffreestanding -fno-stack-protector
        -fno-unwind-tables -fno-asynchronous-unwind-tables -fno-ident
        -fno-tree-loop-distribute-patterns -fno-pic -no-pie
        -Wl,--build-id=none -Wl,-z,noexecstack -Wl,-z,max-page-size=4096
        -Wl,-z,common-page-size=4096 -s)

aarch64-linux-gnu-gcc "${COMMON[@]}" -march=armv8-a -c shim.c -o /tmp/shim-arm64.o
aarch64-linux-gnu-gcc "${COMMON[@]}" -c start_arm64.S -o /tmp/start-arm64.o
aarch64-linux-gnu-gcc "${COMMON[@]}" -Wl,-e,_start \
  /tmp/shim-arm64.o /tmp/start-arm64.o -o "$OUT/arm64-v8a/vshizuku-shim"

arm-linux-gnueabi-gcc "${COMMON[@]}" -march=armv7-a -marm -mfloat-abi=soft \
  -c shim.c -o /tmp/shim-armv7.o
arm-linux-gnueabi-gcc "${COMMON[@]}" -march=armv7-a -marm -mfloat-abi=soft \
  -c start_armv7.S -o /tmp/start-armv7.o
arm-linux-gnueabi-gcc "${COMMON[@]}" -march=armv7-a -marm -mfloat-abi=soft \
  -Wl,-e,_start /tmp/shim-armv7.o /tmp/start-armv7.o \
  -o "$OUT/armeabi-v7a/vshizuku-shim"

ls -l "$OUT/arm64-v8a/vshizuku-shim" "$OUT/armeabi-v7a/vshizuku-shim"

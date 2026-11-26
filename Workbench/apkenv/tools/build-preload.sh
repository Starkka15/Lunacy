#!/bin/bash
# Rebuild only Lunacy's liblunacy-preload.so (same flags as AndroidLuna/tools/build-pdk.sh)
# into H:\lunacy-x86's local-assets.
set -e
SRC=/mnt/h/lunacy-x86/LunaRuntimes/pdk
WORK=/mnt/bliss/lunacy-work/AndroidLuna/local-build/pdk
BIN=/mnt/bliss/tools/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/bin
G=$WORK/sysroot/usr/lib/gcc/arm-linux-gnueabi/12
OUT=/mnt/h/lunacy-x86/AndroidLuna/local-assets/pdk/lib
$BIN/clang --target=armv7-linux-gnueabi -mfloat-abi=softfp -mfpu=neon --sysroot=$WORK/sysroot -fuse-ld=lld -B$G -L$G \
  -O2 -shared -fPIC -Wl,-soname,liblunacy-preload.so "$SRC/libpreload/preload.c" -o /tmp/liblunacy-preload.so -ldl -lpthread
cp /tmp/liblunacy-preload.so "$OUT/liblunacy-preload.so"
ls -la "$OUT/liblunacy-preload.so"

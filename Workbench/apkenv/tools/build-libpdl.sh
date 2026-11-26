#!/bin/bash
# Rebuild only Lunacy's libpdl.so (same flags as AndroidLuna/tools/build-pdk.sh) and copy it
# into H:\lunacy-x86's local-assets so the next APK carries it.
set -e
SRC=/mnt/h/lunacy-x86/LunaRuntimes/pdk
WORK=/mnt/bliss/lunacy-work/AndroidLuna/local-build/pdk
BIN=/mnt/bliss/tools/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/bin
G=$WORK/sysroot/usr/lib/gcc/arm-linux-gnueabi/12
OUT=/mnt/h/lunacy-x86/AndroidLuna/local-assets/pdk/lib
PDK_INC=/opt/PalmPDK/include
$BIN/clang --target=armv7-linux-gnueabi -mfloat-abi=softfp -mfpu=neon --sysroot=$WORK/sysroot -fuse-ld=lld -B$G -L$G \
  -O2 -shared -fPIC -Wl,-soname,libpdl.so -I"$PDK_INC" -I"$PDK_INC/SDL" -I$WORK/sdl-out/include/SDL -I$SRC/sdl-lunacy \
  $SRC/libpdl/pdl.c -o /tmp/libpdl.so -L"$OUT" -l:libSDL-1.2.so.0 -lpthread
cp /tmp/libpdl.so "$OUT/libpdl.so"
echo built; ls -la "$OUT/libpdl.so"

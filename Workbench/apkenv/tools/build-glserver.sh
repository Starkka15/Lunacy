#!/bin/bash
# Rebuild only the shell's GL replay libraries (liblunacygl.so, liblunacygl2.so) for x86_64,
# as AndroidLuna/tools/build-pdk.sh does, into H:\lunacy-x86's local-jni.
set -e
SRC=/mnt/h/lunacy-x86/LunaRuntimes/pdk
WORK=/tmp/glserver-build
BIN=/mnt/bliss/tools/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/bin
PDK_INC=/opt/PalmPDK/include
ABI=${1:-x86_64}; TARGET=${2:-x86_64-linux-android21}
OUT=/mnt/h/lunacy-x86/AndroidLuna/local-jni/$ABI
mkdir -p $WORK && cd $WORK
python3 "$SRC/libgles/gen_gles1.py" server "$PDK_INC/GLES/gl.h" "$PDK_INC/GLES/glext.h" > gles_replay.inc
python3 "$SRC/libgles/gen_gles2.py" server "$PDK_INC/GLES2/gl2.h" "$PDK_INC/GLES2/gl2ext.h" > gles2_replay.inc
$BIN/clang --target=$TARGET -O2 -g -shared -fPIC -Wl,-soname,liblunacygl.so -I. -I"$SRC/libgles" "$SRC/libgles/gl_server.c" \
  -lEGL -lGLESv1_CM -landroid -llog -lm -o liblunacygl.so
$BIN/clang --target=$TARGET -O2 -g -shared -fPIC -DGLES_VERSION=2 -Wl,-soname,liblunacygl2.so -I. -I"$SRC/libgles" "$SRC/libgles/gl_server.c" \
  -lEGL -lGLESv2 -landroid -llog -lm -o liblunacygl2.so
cp liblunacygl.so liblunacygl2.so "$OUT/"
ls -la "$OUT"/liblunacygl*.so

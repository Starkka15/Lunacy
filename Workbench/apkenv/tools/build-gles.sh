#!/bin/bash
# Rebuild only Lunacy's libEGL.so, libGLES_CM.so and libGLESv2.so (same flags as
# AndroidLuna/tools/build-pdk.sh) into H:\lunacy-x86's local-assets. Run in WSL.
set -e
SRC=/mnt/h/lunacy-x86/LunaRuntimes/pdk
WORK=/mnt/bliss/lunacy-work/AndroidLuna/local-build/pdk
BIN=/mnt/bliss/tools/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/bin
G=$WORK/sysroot/usr/lib/gcc/arm-linux-gnueabi/12
OUT=/mnt/h/lunacy-x86/AndroidLuna/local-assets/pdk
PDK_INC=/opt/PalmPDK/include
CC="$BIN/clang --target=armv7-linux-gnueabi -mfloat-abi=softfp -mfpu=neon --sysroot=$WORK/sysroot -fuse-ld=lld -B$G -L$G"
T=$(mktemp -d); cd $T
$CC -O2 -shared -fPIC -Wl,-soname,libEGL.so "$SRC/libegl/egl.c" -o libEGL.so -ldl
cp libEGL.so "$OUT/lib/libEGL.so"
GLES_NEEDS="-L$OUT/lib -l:libSDL-1.2.so.0 -l:libEGL.so"
python3 "$SRC/libgles/gen_gles1.py" client "$PDK_INC/GLES/gl.h" "$PDK_INC/GLES/glext.h" > libgles_cm.c
$CC -O2 -shared -fPIC -Wl,-soname,libGLES_CM.so -Wl,-Bsymbolic -Wl,--no-as-needed -I"$PDK_INC" -I"$SRC/libgles" -I"$SRC/sdl-lunacy" libgles_cm.c -o libGLES_CM.so $GLES_NEEDS -lpthread -lm
python3 "$SRC/libgles/gen_gles2.py" client "$PDK_INC/GLES2/gl2.h" "$PDK_INC/GLES2/gl2ext.h" > libglesv2.c
$CC -O2 -shared -fPIC -Wl,-soname,libGLESv2.so -Wl,-Bsymbolic -Wl,--no-as-needed -I"$PDK_INC" -I"$SRC/libgles" -I"$SRC/sdl-lunacy" libglesv2.c -o libGLESv2.so $GLES_NEEDS -lpthread
cp libGLES_CM.so libGLESv2.so "$OUT/lib/"
for f in libEGL.so libGLES_CM.so libGLESv2.so; do echo "$f: $(readelf -d $OUT/lib/$f | grep NEEDED | sed 's/.*\[\(.*\)\]/\1/' | tr '\n' ' ')"; done
rm -rf $T

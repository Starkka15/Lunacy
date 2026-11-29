#!/bin/bash
# Rebuild only Lunacy's libSDL-1.2.so.0 in the existing build tree (AndroidLuna/tools/build-pdk.sh
# configured it), after copying Lunacy's SDL drivers in again, into H:\lunacy-x86's local-assets.
set -e
SRC=/mnt/h/lunacy-x86/LunaRuntimes/pdk
WORK=/mnt/bliss/lunacy-work/AndroidLuna/local-build/pdk
S=$WORK/SDL-1.2.15
OUT=/mnt/h/lunacy-x86/AndroidLuna/local-assets/pdk/lib
cp $SRC/sdl-lunacy/SDL_lunacyvideo.c $SRC/sdl-lunacy/SDL_lunacyvideo.h $SRC/sdl-lunacy/SDL_lunacyevents.c \
   $SRC/sdl-lunacy/SDL_lunacyevents_c.h $SRC/sdl-lunacy/lunacy_protocol.h $SRC/sdl-lunacy/lunacy_send.h $S/src/video/dummy/
cp $SRC/sdl-lunacy/SDL_lunacyaudio.c $SRC/sdl-lunacy/SDL_lunacyaudio.h $S/src/audio/dummy/
cp $SRC/sdl-lunacy/SDL_lunacyjoystick.c $S/src/joystick/linux/SDL_sysjoystick.c
cd $WORK/sdl-build && make -j8 > make.log 2>&1 && make install > install.log 2>&1
cp $WORK/sdl-out/lib/libSDL-1.2.so.0.11.4 "$OUT/libSDL-1.2.so.0"
ls -la "$OUT/libSDL-1.2.so.0"

#!/bin/sh
# Fills local-assets/ and local-jni/ without the Workbench/vendor clones fetch-assets.sh reads
# (files pulled from codepoet's reference TouchPad, which aren't published). The parts that
# don't depend on the CPU - the frameworks, the webOS root's ROM, the apps fetch-assets.sh adds,
# the PDK runtime's fonts - are taken from a published Lunacy release APK of the same version.
# The native code is then built from source for every ABI, x86_64 included: busybox
# (build-busybox.sh), the PDK runtime and qemu (build-pdk.sh), and Node's launcher against
# nodejs-mobile's prebuilt libnode.so (4 KB pages, as fetch-assets.sh falls back to).
#
#   AndroidLuna/tools/assets-from-release.sh [version]     # default: gradle.properties' versionName
#
# Needs: what build-pdk.sh and build-busybox.sh need (the NDK r28c in ANDROID_NDK, the Palm PDK's
# headers in PDK_INC or /opt/PalmPDK/include, curl, dpkg-deb, python3), plus unzip.
set -e
# unzip exits 1 for warnings only (on /mnt drives it can't set times or modes); 2+ is an error.
unz() { unzip -q "$@" || [ $? -eq 1 ]; }
HERE=$(cd "$(dirname "$0")/.." && pwd)
cd "$HERE"
VER=${1:-$(sed -n 's/^versionName=//p' ../gradle.properties | tr -d '\r')}
NDK=${ANDROID_NDK:-$HOME/Android/Sdk/ndk/android-ndk-r28c}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
[ -x $TC/bin/clang++ ] || { echo "assets-from-release: no NDK at $NDK (set ANDROID_NDK)" >&2; exit 1; }
export ANDROID_NDK=$NDK
REL=local-build/release-$VER
APK=$REL/AndroidLuna-arm64-release.apk
URL=https://github.com/webOSArchive/Lunacy/releases/download/$VER
mkdir -p $REL
get() { curl -sfL "$1" -o "$2.part" && mv "$2.part" "$2" || { rm -f "$2.part"; echo "can't fetch $1" >&2; exit 1; }; }
[ -f $REL/SHA256SUMS ] || get $URL/SHA256SUMS $REL/SHA256SUMS
[ -f $APK ] || get $URL/AndroidLuna-arm64-release.apk $APK
want=$(grep 'AndroidLuna-arm64-release.apk' $REL/SHA256SUMS | cut -d' ' -f1)
[ "$(sha256sum $APK | cut -d' ' -f1)" = "$want" ] || { echo "assets-from-release: $APK doesn't match the release's SHA256SUMS" >&2; exit 1; }

# The release's assets, minus what the build makes itself: src/main/assets (luna, lunacy,
# certs...), CoreApps (bundleCoreApps) and oauth (generateOAuthClients). What is left is
# fetch-assets.sh's output; the PDK runtime's libraries are rebuilt below.
X=$REL/x
rm -rf $X && mkdir -p $X
unz $APK 'assets/*' -d $X
rm -rf local-assets local-assets-arm64 local-assets-x86_64 local-jni
mkdir -p local-assets/apps
for f in fw fw.links rootfs rootfs.index rootfs.links pdk; do mv $X/assets/$f local-assets/; done
rm -rf local-assets/pdk/lib local-assets/pdk/qemu-lib
for app in $X/assets/apps/*; do
    id=${app##*/}
    [ -e ../CoreApps/$id ] || { mv $app local-assets/apps/; echo "app from the release: $id"; }
done
rm -rf $X
# The webOS Archive account: webOS CE's account service in place of HP's.
sh tools/ce-palmprofile.sh

# Node: nodejs-mobile 0.3.3's prebuilt libnode.so for each ABI, and the launcher that makes it
# an executable (as fetch-assets.sh does; see there for why this release).
NMZ=local-build/nodejs-mobile-v0.3.3-android.zip
NM=local-build/nodejs-mobile-v0.3.3
[ -f $NMZ ] || get https://github.com/JaneaSystems/nodejs-mobile/releases/download/nodejs-mobile-v0.3.3/nodejs-mobile-v0.3.3-android.zip $NMZ
[ -d $NM ] || { mkdir -p $NM && unz $NMZ -d $NM; }
for ABI in armeabi-v7a arm64-v8a x86_64; do
    case $ABI in
        armeabi-v7a) CXX=armv7a-linux-androideabi21-clang++; SYS=arm-linux-androideabi ;;
        arm64-v8a)   CXX=aarch64-linux-android21-clang++;    SYS=aarch64-linux-android ;;
        x86_64)      CXX=x86_64-linux-android21-clang++;     SYS=x86_64-linux-android ;;
    esac
    L=$(dirname "$(find $NM -path "*/bin/$ABI/libnode.so" | head -1)")
    [ -f "$L/libnode.so" ] || { echo "assets-from-release: no $ABI libnode.so in $NMZ" >&2; exit 1; }
    J=local-jni/$ABI
    mkdir -p $J
    # Strip and link in a Linux-side temp dir, then copy: on a /mnt (Windows) drive, llvm-strip
    # and the linker fail to set the output file's mode ("Operation not permitted").
    T=$(mktemp -d)
    $TC/bin/llvm-strip --strip-all -o $T/libnode.so $L/libnode.so
    $TC/bin/llvm-strip --strip-all -o $T/libc++_shared.so $TC/sysroot/usr/lib/$SYS/libc++_shared.so
    $TC/bin/$CXX -pie -fPIE -O2 -s -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -o $T/liblunacynode.so tools/node-launcher.cpp -L$L -lnode -llog
    cp $T/libnode.so $T/libc++_shared.so $T/liblunacynode.so $J/
    rm -rf $T
    echo "node: $ABI"
done

# busybox for every ABI (rebuilt when the last build has no x86_64).
BBO=local-build/busybox/out
[ -f $BBO/BUILT ] && [ -f $BBO/x86_64/libbusybox.so ] || NDK=$NDK sh tools/build-busybox.sh
for ABI in armeabi-v7a arm64-v8a x86_64; do cp $BBO/$ABI/libbusybox.so local-jni/$ABI/; done

# The PDK runtime, the shell-side GL and qemu, from source.
sh tools/build-pdk.sh
echo "assets-from-release: local-assets from Lunacy $VER's release, native code built for armeabi-v7a, arm64-v8a and x86_64"

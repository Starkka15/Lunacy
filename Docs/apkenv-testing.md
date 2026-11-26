# apkenv games and PDK games: testing notes and next steps

Working notes for running webOS PDK games, and codepoet's apkenv ports (`com.apkenv.*`), on
Lunacy x86 (BlissOS, the Lunacy ROM VM). Background on how PDK apps run is in `pdk.md`
(section 6b covers apkenv). Evidence files are in `Workbench/apkenv/`.

The rule: **the fix goes in Lunacy, not in the webOS package.** Lunacy is the layer that makes
webOS apps work; a game that runs on a TouchPad should run unmodified.

## Status by game

| Game | Package | Kind | Status on the VM |
|---|---|---|---|
| RoboCop | `com.apkenv.robocop` | apkenv (Unity) | Crash fixed 2026-11-26. With a filled content cache it reaches the main menu (about 23 fps on the VM). A first run stops at "Failed to load content: Dynamic content not found" (open, see below). |
| Need for Speed Hot Pursuit | `com.ea.app.nfshp.pad.na` | PDK (native) | Runs and renders, textured, since 2026-11-26 (see below). Not yet played past the attract screen. |
| Where's My Water | apkenv | apkenv | Worked earlier (pdk.md 6b). |

## How to test a game

1. Install the .ipk from the App Catalog on the device, or push it and use the dev intent:
   `am start -n org.webosarchive.lunacy/.shell.ShellActivity --es install /data/local/tmp/x.ipk`.
2. Launch: `--es launch <appid>`.
3. Pull logcat to the host (`adb logcat -d > file`; on-device `logcat | grep` segfaults) and look at
   the `Lunacy` tag lines starting `pdk [<appid>]`. The PDK app's stdout and stderr land there,
   with its exit code.
4. apkenv writes its own log to `/media/internal/apkenv-<appid>.log` inside the webOS root
   (`files/webos/media/internal/` under `run-as org.webosarchive.lunacy`).
5. **Compare with a TouchPad.** Run the same game on the TouchPad and pull its log with
   `novacom -d usb get file:///media/internal/apkenv-<appid>.log`. The first line where the two
   logs part is where to look.
6. White or missing textures: touch `files/pdk/gldump` in a loop while the game loads and look
   at the formats of `glCompressedTexImage2D` (PVRTC is `0x8C00`-`0x8C03`, ATC `0x8C92`,
   `0x8C93`, `0x87EE`). `LUNACY_GL_TRACE=1` in `files/pdk/env` counts calls by name.
7. Check missing imports before anything else, for any game that exits 127:
   pull the binary with `adb exec-out` (not `adb shell cat`, which mangles binaries), then in WSL
   compare `arm-linux-gnueabi-nm -D --undefined-only <binary>` against
   `--defined-only` on Lunacy's library (libpdl.so, libSDL, and so on).

Notes:
- The VM only boots at 4096 MB. 1.5, 2 and 6 GB all hung.
- Live `/data` resets on reboot: reinstall the games and any pushed test files after one.
- Lunacy x86 is on Lunacy 1.2.0 since 2026-11-26 (merge 15bac42a); RoboCop and NFS were rechecked on it.
- After rebuilding a runtime library, push it straight into `files/pdk/lib/` to test before
  building an APK. `Workbench/apkenv/tools/build-libpdl.sh` rebuilds libpdl alone (in WSL, from
  the sysroot in `/mnt/bliss/lunacy-work`) and copies it into `AndroidLuna/local-assets/pdk/lib/`.

## Need for Speed Hot Pursuit: what was fixed (2026-11-26)

1. **Exit 127, `undefined symbol: PDL_SetFirewallPortStatus`.** The game imports two PDL calls
   Lunacy's libpdl lacked: `PDL_SetFirewallPortStatus` (now a no-op: Android has no firewall for
   an app to open) and `PDL_GetNetInfo` (now real: address, mask and broadcast by interface name
   through ioctl, falling back to the first interface that is up when Android hasn't the
   TouchPad's `eth0`).
2. **Every model drew white.** The game uploads its textures as ATC (`0x8C92`
   GL_ATC_RGB_AMD, `0x8C93` GL_ATC_RGBA_EXPLICIT_ALPHA_AMD), the TouchPad's Adreno format.
   SwiftShader (and Mali, PowerVR, Tegra) refuses it. The GL server now decodes ATC to RGBA8
   when the driver lacks `GL_AMD_compressed_ATC_texture` (`LunaRuntimes/pdk/libgles/atc.h`),
   as it already did for PVRTC. Found with `files/pdk/gldump` touched in a loop during loading
   (`Workbench/apkenv/tools`): the dump lists each `glCompressedTexImage2D`'s format.

Still open:
- `glTexEnvf(GL_TEXTURE_FILTER_CONTROL_EXT, GL_TEXTURE_LOD_BIAS_EXT, ...)` gives
  GL_INVALID_ENUM on SwiftShader every frame. Harmless (no LOD bias), but the GL server could
  drop the call where the extension is missing, to keep the error log clear.
- About 3.5 frames a second on the VM (280 ms a frame): SwiftShader, software GL. Judge speed on
  real hardware only.
- Killing the game: it segfaults (exit 139) after deleting its framebuffers. Check whether a
  normal quit (the card thrown away) does the same.
- The ATC decoder is only built for x86_64 so far (`Workbench/apkenv/tools/build-glserver.sh`).
  The arm and arm64 builds get it from the next full `build-pdk.sh` run. ATC's
  interpolated-alpha format (`0x87EE`) is decoded but untested: no game seen uses it yet.

## RoboCop: what was found (2026-11-26)

Found by decompiling the game's C# and by Mono call tracing:
- ILSpy is at `G:\Tools\ilspycmd`. Decompile `Assembly-CSharp.dll`, `Assembly-CSharp-firstpass.dll`
  and `UnityEngine.dll` from the OBB's `assets/bin/Data/Managed/`.
- `APKENV_MONO_TRACE=T:UnityEngine.AndroidJavaObject,T:GameAnalytics,...`, added to the
  installed `android/apkenv.env`, logs every managed call in those types with its arguments.
  Take it out after.

**The crash.** `BuildInfo.GetBundleVersion()` asks for `getPackageName()` as an
`AndroidJavaObject` and passes it to `getPackageManager().getPackageInfo(name, 0)`. Unity builds
that call's signature by calling `getClass().getName()` on the argument
(`AndroidJNIHelper.GetSignature`). apkenv answers `getClass` by reading `obj->clazz->name`. Its
Java String is `{char *data}` with no class, so the "class" pointer is the text "com.", address
0x2e6d6f63. The TouchPad runs the same apkenv binary (md5 checked). There, that address sits inside
apkenv's own heap (Unity's code loads at 0x2c65xxxx): the read gives a junk name, and apkenv
answers `getPackageInfo` by name anyway. Under qemu the address is unmapped. The first caller is
the analytics event at startup (`GameAnalytics.Log`; the TouchPad's `FlurryGlu.logEvent` line).
The crash that showed after `PlayHavenGlu.show` on a fresh run was the same call.

**Fix, in Lunacy:** the preload maps a read-only page of zeros at 0x2e6d6000 in apkenv
processes only (`apkenv_class_page` in `preload.c`), never over an existing mapping. The bad read
now gives an empty name, where the TouchPad's gave a junk one. The real bug is apkenv's, and is
worth reporting upstream: getClass should answer `java/lang/String` for its strings.

**Second fix, in Lunacy: Unity's cache path.** On the VM, Unity reported an empty
`Application.temporaryCachePath`. So the game's content cache went to `file://./RBC_...`
(`IndexInfo.GetPathToCache()` falls back to "."). apkenv's home is
`/media/internal/.apkenv/<apk>`. The preload maps `/media` to the webOS root for glibc callers,
but Unity runs on apkenv's bionic. Its raw system calls reach qemu, which looks in its `-L` folder
(`files/pdk`) first. PdkHost now links `files/pdk/media` to `files/webos/media` for qemu runs
(`linkMediaForQemu`). With it the path is `/media/internal/.apkenv/robocop.apk/cache/...`, as on
the TouchPad.

**Still open: the first run.** A fresh install loads the content index from the OBB, and Unity's
bundle cache fails: `Failed to open file at path: __lock`, then `CAB-index`, as bare names with no
folder. The game then shows "Failed to load content: Dynamic content not found". The TouchPad
doesn't take that path anymore: its `files/UnityCache/Shared/` already holds three bundles, and
its `cache/RBC_.../index.version` exists. Given a copy of the TouchPad's folder (minus
`files/shader`, see below), the VM goes straight to the main menu. Whether a TouchPad's own first
run hits the same failure is unknown. Testing that means clearing RoboCop's data on the TouchPad,
which is the user's call. A copy of the TouchPad's folder is at
`Workbench/apkenv/robocop/tp-robocop-data.tgz`.

Other things seen:
- With the TouchPad's `files/shader` (Unity's shader cache, built on the Adreno) the VM hung in
  Unity's startup.
- Ruled out on the way: a TouchPad `/proc/meminfo` (Unity uses `sysinfo`, so it still said
  -198 MB); one CPU core (sysfs files, and qemu pinned to one CPU with taskset); the quality tier
  (both devices land on Tier_1, "AndroidLow").
- The game sees memory -198 MB, 4 cores, GPU memory 0 and GPU "Lunacy GLES 2 stream". None of
  that decided the crash.

**Proven, and useful in general:** qemu's `-L files/pdk` prefix serves even the raw system calls
of apkenv's bionic (`tools/rawcat.c`): an absolute path the guest opens comes from
`files/pdk/<path>` when that exists. The `/media` fix works this way, and Lunacy can show bionic
code other TouchPad files the same way.

## Next steps (in order)

1. **RoboCop's first run.** Find where Unity's bundle cache gets its folder: the `__lock` and
   `CAB-index` opens have none. A Mono trace of
   `T:UnityEngine.Caching,T:UnityEngine.WWW,T:Glu.AssetBundles.IndexInfo` on a fresh install
   should show what it asks for and what apkenv answers. Fix it in Lunacy (or report it to apkenv)
   so a fresh install gets past "Dynamic content not found" without a TouchPad's cache.
2. **Report the apkenv getClass bug upstream:** codepoet's Android-to-webOS-Ports,
   `apkenv/modules/unity.c`, the getClass branch of `unity_call_object`. Draft it for the user;
   don't post.
3. **The shader cache from another GPU** (`files/shader`): find out why it hung Unity on the VM.
4. **Present TouchPad facts to apkenv games** only when a game turns out to need them:
   - `sysinfo` memory: needs a hook on apkenv's bionic (as `vfpvec.h` rewrites code for Dead
     Space) or a qemu change;
   - GPU memory;
   - CPU count, through files under qemu `-L`.
5. **Need for Speed Hot Pursuit:** play a race (taps, tilt steering through the accelerometer)
   and record what breaks next. Its fixes are in the ROM prebuilts as of 2026-11-26.
6. **Every other `com.apkenv.*` and PDK game in the catalog:** run each once, check exit codes
   and missing imports (step 7 of "How to test"), and fill in the status table.

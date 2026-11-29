#!/bin/sh
# Lays webOS CE's account service over local-assets/: the palmprofile service (bus name
# com.palm.accountservices) changed for the webOS Archive account. The release APK carries HP's
# own, which asks Palm's servers (lcn.palmws.com, now a parked domain), so signing in to a webOS
# Account in First Use failed with -1 ("unable to get local issuer certificate"). On a phone the
# webOS Community Account Manager package patches it later; WebDroid x86's First Use needs it from
# the start. Luna DE ships the same service (fetch-assets.sh --desktop).
#
# CE's version posts through /usr/bin/curl, which Lunacy provides (services/curl.js).
#
#   AndroidLuna/tools/ce-palmprofile.sh     # run by assets-from-release.sh; safe to rerun
set -e
HERE=$(cd "$(dirname "$0")/.." && pwd)
cd "$HERE"
# webOSArchive/webOS-Community-Edition, pinned so a build always gets the same files.
CE=83b1f385784a93362b0aa614e7dd5159c924e2f1
SRC=https://raw.githubusercontent.com/webOSArchive/webOS-Community-Edition/$CE/build/overlays/community-firstuse/rootfs
SVC=usr/palm/services/com.palm.service.palmprofile
P=local-assets/rootfs/$SVC
[ -d $P ] || { echo "ce-palmprofile: no $P (run assets-from-release.sh first)" >&2; exit 1; }
for f in services.json sources.json utils/palm_profile_util.js \
         handlers/GetAccountInfoAggregateAssistant.js handlers/GetTermsAndConditionsCommandAssistant.js \
         handlers/GetTokenCommandAssistant.js handlers/IsEmailAvailableCommandAssistant.js \
         handlers/LoginProfileCommandAssistant.js handlers/SignOutCommandAssistant.js \
         handlers/SyncDeviceNameCommandAssistant.js handlers/UpdateUsernameCommandAssistant.js; do
    curl -sfL "$SRC/$SVC/$f" -o "$P/$f.part" && mv "$P/$f.part" "$P/$f" ||
        { rm -f "$P/$f.part"; echo "ce-palmprofile: can't fetch $f" >&2; exit 1; }
    # rootfs.index lists every file the root has; CE adds three handlers.
    grep -qx "$SVC/$f" local-assets/rootfs.index || echo "$SVC/$f" >> local-assets/rootfs.index
done
cat > $P/NOTICE <<'NOTICE'
The palmprofile service (bus name com.palm.accountservices): HP's, with the webOS CE project's
changes for the webOS Archive account
(https://github.com/webOSArchive/webOS-Community-Edition, build/overlays/community-firstuse).
HP's part: copyright Palm, Inc. / Hewlett-Packard, never released under an open licence,
distributed by Lunacy as abandonware, like Mojo.
NOTICE
echo "ce-palmprofile: webOS CE's account service ($CE)"

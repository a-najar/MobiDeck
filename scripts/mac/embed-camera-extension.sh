#!/usr/bin/env bash
# Embeds the "MobiDeck Camera" system extension (mac-camera/) and its activation helper in a built app:
#
#   scripts/mac/embed-camera-extension.sh "desktopApp/build/packaging/main/app/MobiDeck Beta.app"
#
#   <App>.app/Contents/Library/SystemExtensions/dev.youdroid.mobideck.camera.extension.systemextension
#   <App>.app/Contents/MacOS/mobideck-sysext      (desktopApp/packaging/macos/helpers/SystemExtensionHelper)
#
# Step 3 of the packaging pipeline (docs/desktop-compose-plan.md, "Phase 6 — division of work"); signing
# is step 4 (scripts/mac/sign-app.sh), so everything is copied UNSIGNED here: the extension is built
# with CODE_SIGNING_ALLOWED=NO, which is enough for structure checks.
#
# Env:
#   MOBIDECK_TEAM_ID   the Developer ID team (e.g. 9647KTC422). Sets the extension's
#                      CMIOExtensionMachServiceName to "<TEAM>.<bundle id>" (its sandbox needs the team
#                      prefix; Xcode fills it in only when it signs). Unset = an ad-hoc structure build.
#
# Idempotent (replaces what it copied before); writes only inside the .app and desktopApp/build/.
# Never submits an activation request: the helper's only run here is --self-test (no OS calls).
# Exit codes: 0 ok, 2 usage, 3 the extension or the helper can't be built (no Xcode), 1 anything else.
set -euo pipefail

usage() { echo "usage: $0 <path/to/App.app>" >&2; exit 2; }
[[ $# -eq 1 ]] || usage
APP="${1%/}"
[[ -d "$APP/Contents/MacOS" && "$APP" == *.app ]] || { echo "[embed-camera-extension] not an app bundle: $APP" >&2; exit 2; }

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="$ROOT/desktopApp/build/mac-camera"
HELPER_SRC="$ROOT/desktopApp/packaging/macos/helpers/SystemExtensionHelper/main.swift"
EXT_ID="dev.youdroid.mobideck.camera.extension"
PLISTBUDDY=/usr/libexec/PlistBuddy
log() { echo "[embed-camera-extension] $*"; }

command -v xcodebuild >/dev/null && command -v swiftc >/dev/null \
  || { log "xcodebuild / swiftc not found (install Xcode): cannot build the Camera Extension." >&2; exit 3; }

mkdir -p "$WORK"
[[ -f "$ROOT/desktopApp/build/.metadata_never_index" ]] || : > "$ROOT/desktopApp/build/.metadata_never_index"

# 1. The extension, unsigned (Release, universal as the project builds it).
log "building $EXT_ID (CODE_SIGNING_ALLOWED=NO)…"
if ! xcodebuild -project "$ROOT/mac-camera/MobiDeckCamera.xcodeproj" -target MobiDeckCameraExtension \
    -configuration Release CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" \
    SYMROOT="$WORK/sym" OBJROOT="$WORK/obj" build >"$WORK/xcodebuild.log" 2>&1; then
  tail -20 "$WORK/xcodebuild.log" >&2
  log "the Camera Extension did not build (full log: $WORK/xcodebuild.log)." >&2
  exit 3
fi
BUILT="$WORK/sym/Release/$EXT_ID.systemextension"
[[ -d "$BUILT" ]] || { log "missing build output $BUILT" >&2; exit 1; }

# 2. Structure checks: sysextd finds the extension by file name = CFBundleIdentifier + ".systemextension".
plist="$BUILT/Contents/Info.plist"
id="$($PLISTBUDDY -c 'Print :CFBundleIdentifier' "$plist")"
[[ "$id" == "$EXT_ID" ]] || { log "bundle id $id != $EXT_ID" >&2; exit 1; }
[[ "$($PLISTBUDDY -c 'Print :CFBundlePackageType' "$plist")" == "SYSX" ]] || { log "not a system extension (CFBundlePackageType)" >&2; exit 1; }
$PLISTBUDDY -c 'Print :CMIOExtension:CMIOExtensionMachServiceName' "$plist" >/dev/null || { log "no CMIOExtension key" >&2; exit 1; }
$PLISTBUDDY -c 'Print :NSSystemExtensionUsageDescription' "$plist" >/dev/null || { log "no NSSystemExtensionUsageDescription" >&2; exit 1; }

# 3. The activation helper, for the launcher's architectures (a jpackage app is single-arch).
launcher="$($PLISTBUDDY -c 'Print :CFBundleExecutable' "$APP/Contents/Info.plist")"
archs="$(lipo -archs "$APP/Contents/MacOS/$launcher" 2>/dev/null || uname -m)"
slices=()
for arch in $archs; do
  out="$WORK/mobideck-sysext-$arch"
  swiftc -O -swift-version 5 -target "$arch-apple-macos13.0" "$HELPER_SRC" -o "$out" 2>"$WORK/swiftc-$arch.log" \
    || { cat "$WORK/swiftc-$arch.log" >&2; log "the helper did not build for $arch." >&2; exit 3; }
  slices+=("$out")
done
lipo -create "${slices[@]}" -output "$WORK/mobideck-sysext"
native="$WORK/mobideck-sysext-$(uname -m)"
if [[ -x "$native" ]]; then
  "$native" --self-test >/dev/null || { log "helper self-test failed" >&2; exit 1; }
fi

# 4. Into the bundle (replacing an earlier copy; nothing is signed yet).
dest="$APP/Contents/Library/SystemExtensions"
mkdir -p "$dest"
rm -rf "$dest/$EXT_ID.systemextension"
ditto "$BUILT" "$dest/$EXT_ID.systemextension"
if [[ -n "${MOBIDECK_TEAM_ID:-}" ]]; then
  $PLISTBUDDY -c "Set :CMIOExtension:CMIOExtensionMachServiceName $MOBIDECK_TEAM_ID.$EXT_ID" \
    "$dest/$EXT_ID.systemextension/Contents/Info.plist"
fi
install -m 0755 "$WORK/mobideck-sysext" "$APP/Contents/MacOS/mobideck-sysext"

log "embedded $EXT_ID ($( $PLISTBUDDY -c 'Print :CFBundleShortVersionString' "$plist" ) build $( $PLISTBUDDY -c 'Print :CFBundleVersion' "$plist" )) and mobideck-sysext ($archs) in $APP"

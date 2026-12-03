#!/usr/bin/env bash
# Signs a built MobiDeck app inside-out under the hardened runtime:
#
#   scripts/mac/sign-app.sh "desktopApp/build/packaging/main/app/MobiDeck Beta.app"
#
# Step 4 of the packaging pipeline (docs/desktop-compose-plan.md, "Phase 6 — division of work").
# Reference: desktop-companion/scripts/dist.ts + electron-builder's mac config (hardenedRuntime,
# entitlements / entitlementsInherit, ad-hoc fallback). Order, innermost first:
#   1. native libraries inside the jars (Contents/app/*.jar: *.dylib, *.jnilib) — notarization
#      scans jars, and the JVM loads these copies after extracting them
#   2. every Mach-O in the bundled JRE (Contents/runtime) and Contents/app, deepest first
#   3. the JRE bundle itself (Contents/runtime)
#   4. nested helper apps (Contents/Library/LoginItems/*.app, LOGIN-SWITCH) and the Camera Extension
#      (Contents/Library/SystemExtensions/*.systemextension, its own sandbox entitlements)
#   5. extra executables in Contents/MacOS (mobideck-sysext: the activation helper)
#   6. the app (its launcher) with desktopApp/packaging/macos/entitlements*.plist
#   7. codesign --verify --deep --strict
#
# Env:
#   CSC_NAME                    signing identity (e.g. "Developer ID Application: … (TEAMID)").
#                               Unset = ad-hoc ("-"): fine locally, cannot activate the Camera Extension.
#   MOBIDECK_TEAM_ID            team for the extension's app group and Mach service name; default: the
#                               "(TEAMID)" in CSC_NAME. The one place the team is worked out: step 4b
#                               also writes the extension's CMIOExtensionMachServiceName = <TEAM>.<id>.
#   MOBIDECK_PROVISION_PROFILE  Developer ID profile with the System Extension capability → copied to
#                               Contents/embedded.provisionprofile; only then does mobideck-sysext get
#                               com.apple.developer.system-extension.install (restricted: without a
#                               profile AMFI kills the process at launch).
#   MOBIDECK_EXTENSION_PROFILE  optional profile for the extension (its embedded.provisionprofile).
#   MOBIDECK_SIGN_JARS=0        skip step 1 (the jars were signed already, see =only).
#   MOBIDECK_SIGN_JARS=only     run step 1 alone and stop. scripts/package-mac.sh does this BEFORE the
#                               AppCDS archive is built: rewriting a jar changes its size and time, and
#                               JDK 17 then silently ignores the archive (-Xshare:auto). The full
#                               signing afterwards runs with MOBIDECK_SIGN_JARS=0.
#
# Idempotent (--force); writes only inside the .app and desktopApp/build/signing. Never notarizes
# (scripts/notarize-mac.sh) and never opens or registers the app.
set -euo pipefail

usage() { echo "usage: $0 <path/to/App.app>" >&2; exit 2; }
[[ $# -eq 1 ]] || usage
APP="${1%/}"
[[ -d "$APP/Contents/MacOS" && "$APP" == *.app ]] || { echo "[sign-app] not an app bundle: $APP" >&2; exit 2; }
APP="$(cd "$APP" && pwd)"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PK="$ROOT/desktopApp/packaging/macos"
WORK="$ROOT/desktopApp/build/signing"
log() { echo "[sign-app] $*"; }

IDENTITY="${CSC_NAME:--}"
if [[ "$IDENTITY" == "-" ]]; then
  ENTITLEMENTS="$PK/entitlements.adhoc.plist"
  TIMESTAMP=(--timestamp=none)
  TEAM=""
  log "No CSC_NAME: ad-hoc signing (local builds only; macOS will not activate the Camera Extension)."
else
  ENTITLEMENTS="$PK/entitlements.plist"
  TIMESTAMP=(--timestamp)
  TEAM="${MOBIDECK_TEAM_ID:-$(sed -nE 's/.*\(([A-Z0-9]{10})\)[[:space:]]*$/\1/p' <<<"$IDENTITY")}"
  [[ -n "$TEAM" ]] || { log "cannot tell the team from CSC_NAME; set MOBIDECK_TEAM_ID." >&2; exit 1; }
fi

# Quiet unless codesign fails (every file it re-signs would print "replacing existing signature").
sign() {
  local out
  if ! out="$(codesign --force --options runtime "${TIMESTAMP[@]}" -s "$IDENTITY" "$@" 2>&1)"; then
    echo "$out" >&2
    return 1
  fi
}
is_macho() { file -b "$1" | grep -q 'Mach-O'; }

rm -rf "$WORK"
mkdir -p "$WORK"
[[ -f "$ROOT/desktopApp/build/.metadata_never_index" ]] || : > "$ROOT/desktopApp/build/.metadata_never_index"

# 1. Native libraries inside jars.
if [[ "${MOBIDECK_SIGN_JARS:-1}" != "0" ]]; then
  while IFS= read -r -d '' jar; do
    entries="$(unzip -Z1 "$jar" 2>/dev/null | grep -E '\.(dylib|jnilib)$' || true)"
    [[ -n "$entries" ]] || continue
    dir="$WORK/jars/$(basename "$jar")"
    mkdir -p "$dir"
    while IFS= read -r entry; do
      unzip -o -q "$jar" "$entry" -d "$dir"
      if is_macho "$dir/$entry"; then sign "$dir/$entry"; fi
    done <<<"$entries"
    (cd "$dir" && printf '%s\n' "$entries" | zip -q "$jar" -@)
    log "signed $(wc -l <<<"$entries" | tr -d ' ') native librar(ies) in $(basename "$jar")"
  done < <(find "$APP/Contents/app" -name '*.jar' -print0 2>/dev/null)
fi
if [[ "${MOBIDECK_SIGN_JARS:-1}" == "only" ]]; then
  log "MOBIDECK_SIGN_JARS=only: native libraries in the jars signed; the bundle is not signed yet."
  exit 0
fi

# 2. Every Mach-O in the JRE and Contents/app, deepest first (executables get the entitlements).
count=0
while IFS= read -r f; do
  [[ -f "$f" && ! -L "$f" ]] || continue
  is_macho "$f" || continue
  if [[ -x "$f" && "$f" != *.dylib && "$f" != *.jnilib ]]; then sign --entitlements "$ENTITLEMENTS" "$f"; else sign "$f"; fi
  count=$((count + 1))
done < <(find "$APP/Contents/runtime" "$APP/Contents/app" -type f 2>/dev/null | awk -F/ '{ print NF "\t" $0 }' | sort -rn | cut -f2-)
log "signed $count Mach-O file(s) in Contents/runtime and Contents/app"

# 3. The JRE bundle.
if [[ -f "$APP/Contents/runtime/Contents/Info.plist" ]]; then
  sign "$APP/Contents/runtime"
fi

# 4a. Nested helper apps (start at login, LOGIN-SWITCH), deepest first.
while IFS= read -r nested; do
  sign "$nested"
  log "signed $(basename "$nested")"
done < <(find "$APP/Contents/Library/LoginItems" -name '*.app' -type d -prune 2>/dev/null | awk -F/ '{ print NF "\t" $0 }' | sort -rn | cut -f2-)

# 4b. The Camera Extension, with its own sandbox entitlements (mac-camera/CameraExtension).
for ext in "$APP"/Contents/Library/SystemExtensions/*.systemextension; do
  [[ -d "$ext" ]] || continue
  ext_entitlements="$WORK/camera-extension.entitlements"
  if [[ -n "$TEAM" ]]; then
    # The sandboxed extension may only register a Mach service inside its app group (<TEAM>.…); the
    # unsigned build left the prefix empty. Set before signing: Info.plist is sealed by the signature.
    ext_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$ext/Contents/Info.plist")"
    /usr/libexec/PlistBuddy -c "Set :CMIOExtension:CMIOExtensionMachServiceName $TEAM.$ext_id" "$ext/Contents/Info.plist"
    sed "s/\$(TeamIdentifierPrefix)/$TEAM./g" "$ROOT/mac-camera/CameraExtension/CameraExtension.entitlements" > "$ext_entitlements"
    if [[ -n "${MOBIDECK_EXTENSION_PROFILE:-}" ]]; then cp "$MOBIDECK_EXTENSION_PROFILE" "$ext/Contents/embedded.provisionprofile"; fi
  else
    # Ad hoc: no team, so no team-prefixed app group; sandbox + loopback networking only (structure build).
    cp "$ROOT/mac-camera/CameraExtension/CameraExtension.entitlements" "$ext_entitlements"
    /usr/libexec/PlistBuddy -c 'Delete :com.apple.security.application-groups' "$ext_entitlements"
  fi
  sign --entitlements "$ext_entitlements" "$ext"
  log "signed $(basename "$ext")"
done

# 5. Extra executables next to the launcher.
launcher="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "$APP/Contents/Info.plist")"
helper="$APP/Contents/MacOS/mobideck-sysext"
if [[ -n "$TEAM" && -n "${MOBIDECK_PROVISION_PROFILE:-}" ]]; then
  cp "$MOBIDECK_PROVISION_PROFILE" "$APP/Contents/embedded.provisionprofile"
  helper_entitlements=(--entitlements "$PK/entitlements.sysext-helper.plist")
else
  helper_entitlements=()
  [[ -f "$helper" ]] && log "mobideck-sysext signed WITHOUT the system-extension entitlement (no identity + profile): the Webcam card will say so."
fi
while IFS= read -r -d '' exe; do
  [[ "$(basename "$exe")" == "$launcher" ]] && continue
  is_macho "$exe" || continue
  if [[ "$exe" == "$helper" ]]; then
    sign ${helper_entitlements[@]+"${helper_entitlements[@]}"} --identifier "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$APP/Contents/Info.plist").sysext" "$exe"
  else
    # e.g. mobideck-login-helper (LOGIN-SWITCH): a stable identifier, not codesign's name+hash default.
    sign --identifier "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$APP/Contents/Info.plist").$(basename "$exe")" "$exe"
  fi
done < <(find "$APP/Contents/MacOS" -type f -print0)

# 6. The app.
sign --entitlements "$ENTITLEMENTS" "$APP"

# 7. Verify.
codesign --verify --deep --strict "$APP"
log "signed $(basename "$APP") with ${IDENTITY/#-/ad-hoc}; codesign --verify --deep --strict: ok"

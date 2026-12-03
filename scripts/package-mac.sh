#!/usr/bin/env bash
# Builds the MobiDeck desktop companion (Kotlin / Compose Desktop) as a macOS DMG (phase 6, PACKAGING).
#
#   scripts/package-mac.sh [--channel beta|stable] [--version X.Y.Z] [--no-appcds] [--notarize] [--plan]
#
# Environment (same names as the Electron build, desktop-companion/scripts/dist.ts):
#   CSC_NAME        signing identity in the keychain, e.g. "Developer ID Application: … (TEAMID)".
#                   Unset: ad-hoc ("-"); fine locally, not for distribution (Gatekeeper blocks it on
#                   other Macs, macOS forgets the Accessibility grant on every rebuild, and an ad-hoc app
#                   can't activate the Camera Extension).
#   MOBIDECK_CHANNEL / MOBIDECK_VERSION   defaults for --channel (beta) / --version (1.0.0).
#   MOBIDECK_JDK    the JDK whose jpackage / jlink build the app (default: Corretto 17 in
#                   ~/Library/Java/JavaVirtualMachines; Android Studio's JBR has no jpackage).
#   JAVA_HOME       the JDK Gradle runs on (default: Android Studio's JBR if present).
#   --notarize      after signing: scripts/notarize-mac.sh on the .app (stapled), then on the DMG.
#                   Needs CSC_NAME = a Developer ID and the notary credentials (see notarize-mac.sh).
#
# Steps (the phase-6 contract, docs/desktop-compose-plan.md):
#   1. :desktopApp:createDistributable                  → desktopApp/build/packaging/main/app/<Name>.app
#      then, with AppCDS: MOBIDECK_SIGN_JARS=only scripts/mac/sign-app.sh <app> (the jars' native
#      libraries are signed first: a jar rewritten after the archive is built makes JDK 17 ignore
#      the archive), then :desktopApp:appCdsArchive -x createDistributable
#   2. scripts/mac/embed-login-helper.sh <app>          (LOGIN-SWITCH; skipped while missing)
#   3. scripts/mac/embed-camera-extension.sh <app>      (SIGNING-EXTENSION; skipped while missing)
#   4. scripts/mac/sign-app.sh <app>                    (SIGNING-EXTENSION; while missing: ad-hoc
#                                                        `codesign --force --deep -s -`, and a real
#                                                        CSC_NAME is refused)
#   5. scripts/check-mac-bundle.sh <app>                (Info.plist, JVM options, runtime, signature)
#   6. DMG (hdiutil ULMO = lzma, macOS 10.15+; ~13% smaller than UDZO) with the app + an /Applications link
#                                                     → desktopApp/build/packaging/dmg/<Name>-<v>-<arch>.dmg,
#                                                        signed with CSC_NAME when one is given
# Writes nothing outside desktopApp/build. Never installs, opens or registers the app.
# --plan prints the steps with the resolved settings and runs nothing.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CHANNEL="${MOBIDECK_CHANNEL:-beta}"
VERSION="${MOBIDECK_VERSION:-1.0.0}"
APPCDS=1 NOTARIZE=0 PLAN=0

usage() { echo "usage: $0 [--channel beta|stable] [--version X.Y.Z] [--no-appcds] [--notarize] [--plan]" >&2; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --channel) [ $# -ge 2 ] || usage; CHANNEL="$2"; shift 2 ;;
    --version) [ $# -ge 2 ] || usage; VERSION="$2"; shift 2 ;;
    --no-appcds) APPCDS=0; shift ;;
    --notarize) NOTARIZE=1; shift ;;
    --plan) PLAN=1; shift ;;
    *) usage ;;
  esac
done

case "$CHANNEL" in
  beta) APP_NAME="MobiDeck Beta" ;;
  stable) APP_NAME="MobiDeck" ;;
  *) echo "package-mac: --channel must be beta or stable, was \"$CHANNEL\"" >&2; exit 2 ;;
esac
# jpackage: MAJOR.MINOR.PATCH with MAJOR > 0.
if ! [[ "$VERSION" =~ ^[1-9][0-9]*\.[0-9]+\.[0-9]+$ ]]; then
  echo "package-mac: --version must be X.Y.Z with X > 0 (jpackage), was \"$VERSION\"" >&2; exit 2
fi

IDENTITY="${CSC_NAME:--}"
MOBIDECK_JDK="${MOBIDECK_JDK:-$HOME/Library/Java/JavaVirtualMachines/corretto-17.0.18/Contents/Home}"
STUDIO_JBR="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
if [ -z "${JAVA_HOME:-}" ] && [ -d "$STUDIO_JBR" ]; then export JAVA_HOME="$STUDIO_JBR"; fi

ARCH="$(uname -m)"
BUILD="$ROOT/desktopApp/build"
APP="$BUILD/packaging/main/app/$APP_NAME.app"
DMG_DIR="$BUILD/packaging/dmg"
DMG="$DMG_DIR/${APP_NAME// /-}-$VERSION-$ARCH.dmg"
STAGE="$BUILD/packaging/dmg-stage"
LSREGISTER=/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister
GRADLE_TASKS=(:desktopApp:createDistributable)
[ "$APPCDS" = 0 ] || GRADLE_TASKS+=(:desktopApp:appCdsArchive)
# The jars are signed before the archive (step 1) when both run; the full signing then leaves them alone.
JARS_FIRST=0
if [ "$APPCDS" = 1 ] && [ -x "$ROOT/scripts/mac/sign-app.sh" ]; then JARS_FIRST=1; fi

step_script() { # name → "run <path>" or "skip (missing)"
  local script="$ROOT/scripts/mac/$1"
  if [ -x "$script" ]; then echo "run scripts/mac/$1"; else echo "skip (scripts/mac/$1 missing)"; fi
}

if [ "$IDENTITY" = "-" ]; then IDENTITY_LABEL="ad-hoc (-)"; else IDENTITY_LABEL="$IDENTITY"; fi
if [ -x "$ROOT/scripts/mac/sign-app.sh" ]; then SIGN_STEP="run scripts/mac/sign-app.sh"
elif [ "$IDENTITY" = "-" ]; then SIGN_STEP="ad-hoc codesign --force --deep -s - (scripts/mac/sign-app.sh missing)"
else SIGN_STEP="refuse: CSC_NAME needs scripts/mac/sign-app.sh (hardened runtime + entitlements)"
fi

if [ "$PLAN" = 1 ]; then
  cat <<EOF
channel:   $CHANNEL ($APP_NAME)
version:   $VERSION
identity:  $IDENTITY_LABEL
jdk:       $MOBIDECK_JDK
1. gradle  ${GRADLE_TASKS[*]} -Pmobideck.channel=$CHANNEL -Pmobideck.version=$VERSION -Pmobideck.jdk=$MOBIDECK_JDK$( [ "$JARS_FIRST" = 0 ] || echo "
   (the jars' native libraries signed between createDistributable and appCdsArchive: MOBIDECK_SIGN_JARS=only)")
2. login helper:     $(step_script embed-login-helper.sh)
3. camera extension: $(step_script embed-camera-extension.sh)
4. sign:             $SIGN_STEP
5. check:            scripts/check-mac-bundle.sh --channel $CHANNEL --version $VERSION
6. dmg:              $DMG$( [ "$IDENTITY" = "-" ] || echo " (signed)")
EOF
  [ "$NOTARIZE" = 0 ] || echo "7. notarize:        scripts/notarize-mac.sh <app> (staple), then <dmg>"
  exit 0
fi

[ "$CHANNEL" = beta ] || echo "package-mac: building the STABLE channel ($APP_NAME, the Electron app's bundle ID and port 7710)."
if [ "$NOTARIZE" = 1 ] && [ "$IDENTITY" = "-" ]; then
  echo "package-mac: --notarize needs CSC_NAME (a Developer ID Application identity)." >&2; exit 2
fi
if [[ "$SIGN_STEP" == refuse:* ]]; then echo "package-mac: ${SIGN_STEP#refuse: }" >&2; exit 2; fi
[ -x "$MOBIDECK_JDK/bin/jpackage" ] || { echo "package-mac: no jpackage in MOBIDECK_JDK=$MOBIDECK_JDK" >&2; exit 2; }
[ "$IDENTITY" != "-" ] || echo "package-mac: no CSC_NAME: ad-hoc signed (local use only, not for distribution)."

echo "==> 1. $APP_NAME $VERSION ($CHANNEL): ${GRADLE_TASKS[*]}"
GRADLE_PROPS=(-Pmobideck.channel="$CHANNEL" -Pmobideck.version="$VERSION" -Pmobideck.jdk="$MOBIDECK_JDK" --console=plain -q)
if [ "$JARS_FIRST" = 1 ]; then
  (cd "$ROOT" && ./gradlew :desktopApp:createDistributable "${GRADLE_PROPS[@]}")
  [ -d "$APP" ] || { echo "package-mac: no app at $APP" >&2; exit 1; }
  echo "==> 1. the jars' native libraries, before the AppCDS archive"
  MOBIDECK_SIGN_JARS=only "$ROOT/scripts/mac/sign-app.sh" "$APP"
  (cd "$ROOT" && ./gradlew :desktopApp:appCdsArchive -x :desktopApp:createDistributable "${GRADLE_PROPS[@]}")
else
  (cd "$ROOT" && ./gradlew "${GRADLE_TASKS[@]}" "${GRADLE_PROPS[@]}")
fi
[ -d "$APP" ] || { echo "package-mac: no app at $APP" >&2; exit 1; }

run_step() { # name label
  local script="$ROOT/scripts/mac/$1"
  if [ -x "$script" ]; then echo "==> $2: scripts/mac/$1"; "$script" "$APP"; else echo "==> $2: skipped (scripts/mac/$1 missing)"; fi
}
run_step embed-login-helper.sh "2. login helper"
run_step embed-camera-extension.sh "3. camera extension"

echo "==> 4. sign: $SIGN_STEP"
if [ -x "$ROOT/scripts/mac/sign-app.sh" ]; then
  # reads CSC_NAME itself (unset: ad-hoc); the jars were signed in step 1 when the archive was built
  if [ "$JARS_FIRST" = 1 ]; then MOBIDECK_SIGN_JARS=0 "$ROOT/scripts/mac/sign-app.sh" "$APP"; else "$ROOT/scripts/mac/sign-app.sh" "$APP"; fi
else
  /usr/bin/codesign --force --deep --sign - "$APP"
fi

echo "==> 5. check"
"$ROOT/scripts/check-mac-bundle.sh" "$APP" --channel "$CHANNEL" --version "$VERSION"

if [ "$NOTARIZE" = 1 ]; then
  echo "==> notarize the app"
  "$ROOT/scripts/notarize-mac.sh" "$APP"
fi

echo "==> 6. dmg"
rm -rf "$STAGE" && mkdir -p "$STAGE" "$DMG_DIR"
/usr/bin/ditto "$APP" "$STAGE/$APP_NAME.app" # keeps the jars' times (the AppCDS archive checks them)
ln -s /Applications "$STAGE/Applications"
rm -f "$DMG"
/usr/bin/hdiutil create -quiet -volname "$APP_NAME" -srcfolder "$STAGE" -fs HFS+ -format ULMO "$DMG"
"$LSREGISTER" -u "$STAGE/$APP_NAME.app" >/dev/null 2>&1 || true
rm -rf "$STAGE"
[ "$IDENTITY" = "-" ] || /usr/bin/codesign --force --timestamp --sign "$IDENTITY" "$DMG"
/usr/bin/hdiutil verify -quiet "$DMG"
[ "$NOTARIZE" = 0 ] || "$ROOT/scripts/notarize-mac.sh" "$DMG"
"$LSREGISTER" -u "$APP" >/dev/null 2>&1 || true

echo "app: $APP ($(du -sh "$APP" | cut -f1))"
echo "dmg: $DMG ($(du -h "$DMG" | cut -f1))"

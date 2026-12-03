#!/usr/bin/env bash
# Checks a packaged MobiDeck desktop app (phase 6, PACKAGING). Read-only unless --run is given.
#
#   scripts/check-mac-bundle.sh <App.app> [--channel beta|stable] [--version X.Y.Z] [--team TEAMID] [--skip-signature] [--run]
#
# - Info.plist: name, executable and bundle ID agree with the build-info.properties baked into the app
#   (generated from -Pmobideck.channel, which BuildInfoTest ties to ReleaseChannel); LSUIElement; the
#   usage strings (Apple Events, local network, camera); Bonjour _mobideck._tcp; macOS 13.0; the version;
#   the icon.
# - Launcher .cfg: --enable-native-access=ALL-UNNAMED (D20), an -Xmx (D26), the AppCDS archive named
#   exactly when it is there, and no absolute path (everything through $APPDIR: no file outside the bundle).
# - Runtime: the jlink modules the app needs. No symlink that leaves the bundle.
# - Start at login (LOGIN-SWITCH): Contents/MacOS/mobideck-login-helper and the agent plist
#   Contents/Library/LaunchAgents/<bundle ID>.login.plist (the name SmAppServiceLoginItem looks for):
#   its Label, BundleProgram = the helper, ProgramArguments = helper launch --at-login, the bundle ID.
# - Camera Extension, when embedded: on a team-signed bundle its CMIOExtensionMachServiceName starts with
#   the team (the team from --team, else from the app's signature; ad-hoc: noted, not checked).
# - Signature: codesign --verify --deep --strict (any identity, ad-hoc included) unless --skip-signature.
# - --run: the headless check. The bundle's executable with --headless start --no-os (every OS edge off, no mDNS), a temp
#   MOBIDECK_HOME (seeded with a deck without openApp keys, so no osascript icon lookups), camera ports
#   7721 / 7722 and port ${CHECK_PORT:-7712}; prints the time to "listening", stops it with SIGTERM and
#   fails if it spawned osascript. Never opens or registers the app (lsregister -u afterwards).
#
# Prints "ok: …" / "FAIL: …" lines; exits 1 if any check failed, 2 on bad usage.
set -uo pipefail

usage() { echo "usage: $0 <App.app> [--channel beta|stable] [--version X.Y.Z] [--team TEAMID] [--skip-signature] [--run]" >&2; exit 2; }

APP="" CHANNEL="" VERSION="" TEAM="" SKIP_SIGNATURE=0 RUN=0
while [ $# -gt 0 ]; do
  case "$1" in
    --channel) [ $# -ge 2 ] || usage; CHANNEL="$2"; shift 2 ;;
    --version) [ $# -ge 2 ] || usage; VERSION="$2"; shift 2 ;;
    --team) [ $# -ge 2 ] || usage; TEAM="$2"; shift 2 ;;
    --skip-signature) SKIP_SIGNATURE=1; shift ;;
    --run) RUN=1; shift ;;
    -*) usage ;;
    *) [ -z "$APP" ] || usage; APP="${1%/}"; shift ;;
  esac
done
[ -n "$APP" ] || usage
[ -d "$APP" ] || { echo "FAIL: no app bundle at $APP"; echo "bundle check FAILED: $APP"; exit 1; }

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FAILED=0
ok() { echo "ok: $*"; }
fail() { echo "FAIL: $*"; FAILED=1; }
check() { local what="$1"; shift; if "$@"; then ok "$what"; else fail "$what"; fi; }

CONTENTS="$APP/Contents"
PLIST="$CONTENTS/Info.plist"
plist() { /usr/bin/plutil -extract "$1" raw -o - "$PLIST" 2>/dev/null; }

# ---- build info baked into the app ----
JAR="$(ls "$CONTENTS"/app/desktopApp-*.jar 2>/dev/null | head -n 1)"
BUILD_INFO=""
[ -n "$JAR" ] && BUILD_INFO="$(/usr/bin/unzip -p "$JAR" dev/youdroid/mobideck/desktop/app/build-info.properties 2>/dev/null)"
info() { printf '%s\n' "$BUILD_INFO" | sed -n "s/^$1=//p" | head -n 1; }
if [ -z "$BUILD_INFO" ]; then
  fail "build-info.properties in the app's desktopApp jar"
  echo "bundle check FAILED: $APP"
  exit 1
fi
APP_NAME="$(info appName)"; BUNDLE_ID="$(info bundleId)"
ok "build info: channel $(info channel), $APP_NAME $(info version), $BUNDLE_ID, port $(info port)"
[ -z "$CHANNEL" ] || check "channel is $CHANNEL" test "$(info channel)" = "$CHANNEL"
[ -z "$VERSION" ] || check "build version is $VERSION" test "$(info version)" = "$VERSION"

# ---- Info.plist ----
check "Info.plist is valid" /usr/bin/plutil -lint -s "$PLIST"
check "CFBundleIdentifier = $BUNDLE_ID" test "$(plist CFBundleIdentifier)" = "$BUNDLE_ID"
check "CFBundleName = $APP_NAME" test "$(plist CFBundleName)" = "$APP_NAME"
check "CFBundleExecutable = $APP_NAME" test "$(plist CFBundleExecutable)" = "$APP_NAME"
check "executable Contents/MacOS/$APP_NAME" test -x "$CONTENTS/MacOS/$APP_NAME"
check "LSUIElement (menu bar only)" test "$(plist LSUIElement)" = "true"
check "LSMinimumSystemVersion = 13.0" test "$(plist LSMinimumSystemVersion)" = "13.0"
check "CFBundleShortVersionString = $(info version)" test "$(plist CFBundleShortVersionString)" = "$(info version)"
for key in NSAppleEventsUsageDescription NSLocalNetworkUsageDescription NSCameraUsageDescription; do
  check "$key" test -n "$(plist "$key")"
done
check "NSBonjourServices has _mobideck._tcp" test "$(plist NSBonjourServices.0)" = "_mobideck._tcp"
ICON="$(plist CFBundleIconFile)"
check "icon Contents/Resources/$ICON" test -n "$ICON" -a -s "$CONTENTS/Resources/$ICON"

# ---- launcher .cfg ----
CFG="$CONTENTS/app/$APP_NAME.cfg"
if [ -f "$CFG" ]; then
  check "JVM option --enable-native-access=ALL-UNNAMED (D20)" grep -qxF 'java-options=--enable-native-access=ALL-UNNAMED' "$CFG"
  check "JVM option -Xmx (D26)" grep -qE '^java-options=-Xmx[0-9]+[mMgG]$' "$CFG"
  ABSOLUTE="$(grep -E '^(app\.classpath|java-options)=' "$CFG" | grep -E '=/|:/' || true)"
  check "no absolute path in the .cfg (all through \$APPDIR)" test -z "$ABSOLUTE"
  [ -z "$ABSOLUTE" ] || printf '      %s\n' "$ABSOLUTE"
  ARCHIVE_OPTION="$(sed -n 's/^java-options=-XX:SharedArchiveFile=\$APPDIR\///p' "$CFG")"
  if [ -n "$ARCHIVE_OPTION" ]; then
    check "AppCDS archive app/$ARCHIVE_OPTION" test -s "$CONTENTS/app/$ARCHIVE_OPTION"
  elif ls "$CONTENTS"/app/*.jsa >/dev/null 2>&1; then
    fail "a .jsa in app/ that the .cfg does not name"
  else
    echo "note: no AppCDS archive (appCdsArchive not run)"
  fi
else
  fail "launcher config app/$APP_NAME.cfg"
fi

# ---- runtime ----
RELEASE="$CONTENTS/runtime/Contents/Home/release"
if [ -f "$RELEASE" ]; then
  MODULES=" $(sed -n 's/^MODULES="\(.*\)"$/\1/p' "$RELEASE") "
  for module in java.base java.desktop java.logging java.management java.net.http jdk.accessibility jdk.crypto.ec jdk.unsupported; do
    case "$MODULES" in *" $module "*) ;; *) fail "runtime module $module" ;; esac
  done
  ok "runtime modules:$MODULES"
else
  fail "runtime release file (Contents/runtime/Contents/Home/release)"
fi

# ---- nothing outside the bundle ----
APP_REAL="$(cd "$APP" && pwd -P)"
OUTSIDE=""
while IFS= read -r -d '' link; do
  target="$(cd "$(dirname "$link")" && cd "$(dirname "$(readlink "$link")")" 2>/dev/null && pwd -P)"
  case "$target" in "$APP_REAL"|"$APP_REAL"/*) ;; *) OUTSIDE="$OUTSIDE $link" ;; esac
done < <(find "$APP" -type l -print0)
check "no symlink leaves the bundle" test -z "$OUTSIDE"

# ---- start at login (the bundled agent SMAppService registers) ----
LOGIN_HELPER="mobideck-login-helper"
check "login helper Contents/MacOS/$LOGIN_HELPER" test -x "$CONTENTS/MacOS/$LOGIN_HELPER"
AGENT="$CONTENTS/Library/LaunchAgents/$BUNDLE_ID.login.plist"
if [ -f "$AGENT" ]; then
  agent() { /usr/bin/plutil -extract "$1" raw -o - "$AGENT" 2>/dev/null; }
  check "login agent plist is valid" /usr/bin/plutil -lint -s "$AGENT"
  check "login agent Label = $BUNDLE_ID.login" test "$(agent Label)" = "$BUNDLE_ID.login"
  check "login agent BundleProgram = Contents/MacOS/$LOGIN_HELPER" test "$(agent BundleProgram)" = "Contents/MacOS/$LOGIN_HELPER"
  AGENT_ARGS="$(agent ProgramArguments.0) $(agent ProgramArguments.1) $(agent ProgramArguments.2)|$(agent ProgramArguments.3)"
  check "login agent runs $LOGIN_HELPER launch --at-login" test "$AGENT_ARGS" = "$LOGIN_HELPER launch --at-login|"
  check "login agent AssociatedBundleIdentifiers = $BUNDLE_ID" test "$(agent AssociatedBundleIdentifiers.0)" = "$BUNDLE_ID"
else
  fail "login agent Contents/Library/LaunchAgents/$BUNDLE_ID.login.plist"
fi

# ---- camera extension ----
EXTENSION="$CONTENTS/Library/SystemExtensions/dev.youdroid.mobideck.camera.extension.systemextension"
if [ -d "$EXTENSION" ]; then
  MACH_NAME="$(/usr/bin/plutil -extract CMIOExtension.CMIOExtensionMachServiceName raw -o - "$EXTENSION/Contents/Info.plist" 2>/dev/null)"
  if [ -z "$TEAM" ] && [ "$SKIP_SIGNATURE" = 0 ]; then
    TEAM="$(/usr/bin/codesign -dv "$APP" 2>&1 | sed -n 's/^TeamIdentifier=//p' | head -n 1)"
    [ "$TEAM" != "not set" ] || TEAM=""
  fi
  if [ -n "$TEAM" ]; then
    check "camera extension Mach service $MACH_NAME starts with the team $TEAM" test "${MACH_NAME#"$TEAM".}" != "$MACH_NAME"
  else
    echo "note: camera extension Mach service $MACH_NAME not checked (no team: ad-hoc build)"
  fi
else
  echo "note: no camera extension embedded"
fi

# ---- signature ----
if [ "$SKIP_SIGNATURE" = 1 ]; then
  echo "note: signature not checked (--skip-signature)"
else
  check "codesign --verify --deep --strict" /usr/bin/codesign --verify --deep --strict "$APP"
fi

# ---- the headless check ----
PORT="${CHECK_PORT:-7712}"
if [ "$RUN" = 1 ] && [ "$PORT" = 7710 ]; then
  fail "never port 7710 (the installed MobiDeck): headless check not run"
elif [ "$RUN" = 1 ]; then
  HOME_DIR="$(mktemp -d "${TMPDIR:-/tmp}/mobideck-check.XXXXXX")"
  cp "$ROOT/desktopApp/packaging/macos/appcds/training-profile.json" "$HOME_DIR/profile.json"
  LOG="$HOME_DIR/headless.log"
  START=$(/usr/bin/perl -MTime::HiRes=time -e 'printf "%.3f", time')
  env -u MOBIDECK_PORT -u JAVA_TOOL_OPTIONS MOBIDECK_HOME="$HOME_DIR" MOBIDECK_CAMERA_PORT=7721 MOBIDECK_WEBCAM_HTTP_PORT=7722 \
    "$CONTENTS/MacOS/$APP_NAME" --headless start --port "$PORT" --no-os >"$LOG" 2>&1 &
  PID=$!
  LISTENING=""
  SPAWNED=""
  for _ in $(seq 1 600); do
    kids="$(pgrep -P "$PID" -l 2>/dev/null | grep -i osascript || true)"
    [ -z "$kids" ] || SPAWNED="$SPAWNED $kids"
    if grep -q "listening on" "$LOG"; then LISTENING=1; break; fi
    kill -0 "$PID" 2>/dev/null || break
    sleep 0.1
  done
  END=$(/usr/bin/perl -MTime::HiRes=time -e 'printf "%.3f", time')
  sleep 1
  kids="$(pgrep -P "$PID" -l 2>/dev/null | grep -i osascript || true)"
  [ -z "$kids" ] || SPAWNED="$SPAWNED $kids"
  kill -TERM "$PID" 2>/dev/null
  wait "$PID" 2>/dev/null
  CODE=$?
  if [ -n "$LISTENING" ]; then
    ok "headless start listening on $PORT after $(printf "%.2f" "$(echo "$END - $START" | bc)")s (stopped by SIGTERM, exit $CODE)"
  else
    fail "headless start (log: $LOG)"; sed 's/^/      /' "$LOG" | tail -n 20
  fi
  check "no osascript spawned by the headless start" test -z "$SPAWNED"
  if [ -n "${ARCHIVE_OPTION:-}" ]; then
    # The archive is used, not only present: a jar changed after it was built (e.g. re-signed) makes
    # -Xshare:auto drop it silently. `--headless help` loads the startup classes and exits.
    CDS_LOG="$HOME_DIR/cds.log"
    env -u MOBIDECK_PORT MOBIDECK_HOME="$HOME_DIR" JAVA_TOOL_OPTIONS="-Xlog:class+load=info" \
      "$CONTENTS/MacOS/$APP_NAME" --headless help >"$CDS_LOG" 2>&1 || true
    SHARED="$(grep -c 'source: shared objects file' "$CDS_LOG" || true)"
    check "AppCDS archive maps at run time ($SHARED classes from it)" test "${SHARED:-0}" -gt 100
  fi
  [ -z "$LISTENING" ] || rm -rf "$HOME_DIR"
  /System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -u "$APP" >/dev/null 2>&1 || true
fi

[ "$FAILED" = 0 ] && echo "bundle check passed: $APP" || echo "bundle check FAILED: $APP"
exit "$FAILED"

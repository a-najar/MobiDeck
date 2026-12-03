#!/usr/bin/env bash
# Packaging pipeline step 2 (phase 6 LOGIN-SWITCH): start at login from the bundle.
#
#   scripts/mac/embed-login-helper.sh "<path>/MobiDeck Beta.app"
#
# Builds desktopApp/packaging/macos/helpers/LoginItemHelper (a Swift CLI over SMAppService) for the
# launcher's architectures and embeds into the app:
#   Contents/MacOS/mobideck-login-helper                 (Bundle.main = the app, for SMAppService)
#   Contents/Library/LaunchAgents/<CFBundleIdentifier>.login.plist
#                                                        (the agent SMAppService.agent registers: it
#                                                         runs `mobideck-login-helper launch --at-login`,
#                                                         which opens the app through LaunchServices and
#                                                         exits, so the job never owns the app's process)
# The label is <bundle ID>.login, as ReleaseChannel.loginItemLabel; the app's SmAppServiceLoginItem
# looks for exactly that file name.
#
# Idempotent; writes only inside the .app and desktopApp/build/login-helper. Never registers,
# launches or opens anything. Signing comes after (scripts/mac/sign-app.sh signs the helper with
# the app, inside-out). Env: MOBIDECK_MACOS_MIN (deployment target, default 11.0 — the helper
# itself refuses below 13 and the app then uses its LaunchAgent fallback).
set -euo pipefail

die() { echo "embed-login-helper: $*" >&2; exit 1; }

APP="${1:-}"
[ -n "$APP" ] || die "usage: embed-login-helper.sh <App.app>"
APP="${APP%/}"
INFO="$APP/Contents/Info.plist"
[ -f "$INFO" ] || die "not an app bundle (no Contents/Info.plist): $APP"

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
SRC="$ROOT/desktopApp/packaging/macos/helpers/LoginItemHelper"
OUT="$ROOT/desktopApp/build/login-helper"
HELPER_NAME="mobideck-login-helper"
MIN_MACOS="${MOBIDECK_MACOS_MIN:-11.0}"

BUNDLE_ID="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$INFO")" || die "no CFBundleIdentifier in $INFO"
EXECUTABLE="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "$INFO")" || die "no CFBundleExecutable in $INFO"
[ -f "$APP/Contents/MacOS/$EXECUTABLE" ] || die "missing launcher: Contents/MacOS/$EXECUTABLE"
case "$BUNDLE_ID" in
  dev.youdroid.mobideck.companion|dev.youdroid.mobideck.companion.beta) ;;
  *) die "unexpected bundle ID $BUNDLE_ID (expected a MobiDeck companion channel)" ;;
esac
LABEL="$BUNDLE_ID.login"

# The launcher's architectures (jpackage builds it for the JDK's); fall back to this Mac's.
ARCHS="$(lipo -archs "$APP/Contents/MacOS/$EXECUTABLE" 2>/dev/null || true)"
[ -n "$ARCHS" ] || ARCHS="$(uname -m)"
# Plain arm64 / x86_64 slices only (arm64e variants of a system binary map to arm64).
plain_archs() {
  local a
  for a in "$@"; do
    case "$a" in
      arm64*) echo arm64 ;;
      x86_64*) echo x86_64 ;;
    esac
  done
}
# shellcheck disable=SC2086
ARCHS="$(plain_archs $ARCHS | sort -u | tr '\n' ' ')"
ARCHS="${ARCHS% }"
[ -n "$ARCHS" ] || die "no arm64 / x86_64 architecture in the launcher"

mkdir -p "$OUT"
SLICES=()
for arch in $ARCHS; do
  slice="$OUT/$arch/$HELPER_NAME"
  mkdir -p "$OUT/$arch"
  xcrun swiftc -O -target "$arch-apple-macos$MIN_MACOS" "$SRC/main.swift" -o "$slice" -module-cache-path "$OUT/module-cache"
  SLICES+=("$slice")
done
if [ "${#SLICES[@]}" -gt 1 ]; then
  lipo -create "${SLICES[@]}" -output "$OUT/$HELPER_NAME"
else
  cp -f "${SLICES[0]}" "$OUT/$HELPER_NAME"
fi

install -m 0755 "$OUT/$HELPER_NAME" "$APP/Contents/MacOS/$HELPER_NAME"

xml_escape() { sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g'; }
sed_escape() { sed -e 's/[\/&|]/\\&/g'; }
label_x="$(printf '%s' "$LABEL" | xml_escape | sed_escape)"
helper_x="$(printf '%s' "$HELPER_NAME" | xml_escape | sed_escape)"
id_x="$(printf '%s' "$BUNDLE_ID" | xml_escape | sed_escape)"

AGENTS="$APP/Contents/Library/LaunchAgents"
mkdir -p "$AGENTS"
AGENT_PLIST="$AGENTS/$LABEL.plist"
sed -e "s|@LABEL@|$label_x|g" -e "s|@HELPER@|$helper_x|g" -e "s|@BUNDLE_ID@|$id_x|g" \
  "$SRC/agent.plist.template" > "$AGENT_PLIST"
chmod 0644 "$AGENT_PLIST"
plutil -lint -s "$AGENT_PLIST" || die "generated an invalid plist: $AGENT_PLIST"
grep -q '@[A-Z_]*@' "$AGENT_PLIST" && die "unreplaced placeholder in $AGENT_PLIST"

echo "embed-login-helper: $HELPER_NAME ($ARCHS) and $LABEL.plist embedded in $APP"

#!/usr/bin/env bash
# Notarizes and staples a Developer ID signed MobiDeck .app or .dmg (phase 6, PACKAGING).
# Needs the user's Apple Developer account; agents never run it (only --plan).
#
#   scripts/notarize-mac.sh <MobiDeck Beta.app | file.dmg> [--plan]
#
# Credentials, from the environment (never arguments, never written anywhere):
#   NOTARY_KEYCHAIN_PROFILE   a profile saved with `xcrun notarytool store-credentials` (preferred), or
#   APPLE_ID + APPLE_TEAM_ID + APPLE_APP_SPECIFIC_PASSWORD   (the names electron-builder uses; the
#                             password is an app-specific password from appleid.apple.com).
#
# An .app is zipped (ditto --keepParent) into desktopApp/build/packaging/notarize/, submitted, and the
# ticket stapled to the .app; a .dmg is submitted and stapled as is. `notarytool submit --wait` blocks
# until Apple answers; a rejection prints the notary log and exits 1. --plan prints the commands
# (password masked) and runs nothing.
set -euo pipefail

usage() { echo "usage: $0 <App.app | file.dmg> [--plan]" >&2; exit 2; }
TARGET="" PLAN=0
while [ $# -gt 0 ]; do
  case "$1" in
    --plan) PLAN=1; shift ;;
    -*) usage ;;
    *) [ -z "$TARGET" ] || usage; TARGET="${1%/}"; shift ;;
  esac
done
[ -n "$TARGET" ] || usage
case "$TARGET" in
  *.app) KIND=app; [ -d "$TARGET" ] || { echo "notarize-mac: no app at $TARGET" >&2; exit 2; } ;;
  *.dmg) KIND=dmg; [ -f "$TARGET" ] || { echo "notarize-mac: no DMG at $TARGET" >&2; exit 2; } ;;
  *) echo "notarize-mac: expected a .app or a .dmg, got $TARGET" >&2; exit 2 ;;
esac

if [ -n "${NOTARY_KEYCHAIN_PROFILE:-}" ]; then
  AUTH=(--keychain-profile "$NOTARY_KEYCHAIN_PROFILE")
  AUTH_SHOWN="--keychain-profile $NOTARY_KEYCHAIN_PROFILE"
else
  missing=()
  for var in APPLE_ID APPLE_TEAM_ID APPLE_APP_SPECIFIC_PASSWORD; do [ -n "${!var:-}" ] || missing+=("$var"); done
  if [ ${#missing[@]} -gt 0 ]; then
    echo "notarize-mac: set NOTARY_KEYCHAIN_PROFILE, or APPLE_ID, APPLE_TEAM_ID and APPLE_APP_SPECIFIC_PASSWORD (missing: ${missing[*]})." >&2
    exit 2
  fi
  AUTH=(--apple-id "$APPLE_ID" --team-id "$APPLE_TEAM_ID" --password "$APPLE_APP_SPECIFIC_PASSWORD")
  AUTH_SHOWN="--apple-id $APPLE_ID --team-id $APPLE_TEAM_ID --password ********"
fi

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$ROOT/desktopApp/build/packaging/notarize"
if [ "$KIND" = app ]; then
  NAME="$(basename "$TARGET" .app)"
  UPLOAD="$WORK/${NAME// /-}.zip"
else
  UPLOAD="$TARGET"
fi

if [ "$PLAN" = 1 ]; then
  [ "$KIND" = dmg ] || echo "ditto -c -k --keepParent \"$TARGET\" \"$UPLOAD\""
  echo "xcrun notarytool submit \"$UPLOAD\" $AUTH_SHOWN --wait --output-format json"
  echo "xcrun stapler staple \"$TARGET\""
  echo "xcrun stapler validate \"$TARGET\""
  exit 0
fi

# A notarized upload must be Developer ID signed with the hardened runtime: fail early, not after the upload.
VERIFY=(--verify --strict)
[ "$KIND" = dmg ] || VERIFY+=(--deep)
if ! /usr/bin/codesign "${VERIFY[@]}" "$TARGET" 2>/dev/null; then
  echo "notarize-mac: $TARGET is not validly signed" >&2; exit 1
fi
if /usr/bin/codesign -dv "$TARGET" 2>&1 | grep -q "Signature=adhoc"; then
  echo "notarize-mac: $TARGET is ad-hoc signed; notarization needs a Developer ID (CSC_NAME)" >&2; exit 1
fi

if [ "$KIND" = app ]; then
  mkdir -p "$WORK" && rm -f "$UPLOAD"
  /usr/bin/ditto -c -k --keepParent "$TARGET" "$UPLOAD"
fi
echo "==> notarytool submit $(basename "$UPLOAD") (waits for Apple)"
RESULT="$(xcrun notarytool submit "$UPLOAD" "${AUTH[@]}" --wait --output-format json)"
echo "$RESULT"
STATUS="$(printf '%s' "$RESULT" | /usr/bin/plutil -extract status raw -o - - 2>/dev/null || true)"
ID="$(printf '%s' "$RESULT" | /usr/bin/plutil -extract id raw -o - - 2>/dev/null || true)"
if [ "$STATUS" != "Accepted" ]; then
  echo "notarize-mac: notarization ${STATUS:-failed} for $TARGET" >&2
  [ -z "$ID" ] || xcrun notarytool log "$ID" "${AUTH[@]}" >&2 || true
  exit 1
fi
[ "$KIND" = dmg ] || rm -f "$UPLOAD"
xcrun stapler staple "$TARGET"
xcrun stapler validate "$TARGET"
echo "notarized and stapled: $TARGET"

#!/bin/sh
# Build, install and launch MobiDeck on ONE iOS simulator, chosen by UDID: several simulators on the
# dev Mac share the name "iPhone 17e", so `name=…` destinations and `booted` are ambiguous (F14).
#
# Usage (any directory):  iosApp/scripts/simulator.sh [run|build|install|launch|openurl <url>|udid]
#   run      build + install + launch (default)
#   openurl  e.g. 'mobideck://pair?v=1&host=127.0.0.1&port=7710&id=srv&name=Mac&code=123456'
#   udid     print the simulator this script targets
# Environment:
#   SIMULATOR_UDID  the simulator to use (default: the team's dev simulator below; `xcrun simctl list devices`)
#   DERIVED_DATA    xcodebuild -derivedDataPath (default: build/xcode-sim under MobiDeck/)
#   DRY_RUN=1       print the commands instead of running them
set -eu

DEFAULT_SIMULATOR_UDID=28A22BF7-2E7F-4FBF-913C-E3CF9F263407
UDID="${SIMULATOR_UDID:-$DEFAULT_SIMULATOR_UDID}"
BUNDLE_ID=dev.youdroid.mobideck

cd "$(dirname "$0")/../.."
DERIVED="${DERIVED_DATA:-build/xcode-sim}"
APP="$DERIVED/Build/Products/Debug-iphonesimulator/MobiDeck.app"

run() {
  if [ -n "${DRY_RUN:-}" ]; then echo "$*"; else "$@"; fi
}

build() {
  run xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator \
    -destination "id=$UDID" -derivedDataPath "$DERIVED" build CODE_SIGNING_ALLOWED=NO
}

install() {
  # `boot` fails when the simulator is already booted; that is fine.
  run xcrun simctl boot "$UDID" 2>/dev/null || true
  run xcrun simctl install "$UDID" "$APP"
}

launch() {
  run xcrun simctl launch "$UDID" "$BUNDLE_ID"
}

case "${1:-run}" in
  run) build && install && launch ;;
  build) build ;;
  install) install ;;
  launch) launch ;;
  openurl)
    [ $# -ge 2 ] || { echo "usage: $0 openurl <url>" >&2; exit 64; }
    run xcrun simctl openurl "$UDID" "$2"
    ;;
  udid) echo "$UDID" ;;
  *) echo "usage: $0 [run|build|install|launch|openurl <url>|udid]" >&2; exit 64 ;;
esac

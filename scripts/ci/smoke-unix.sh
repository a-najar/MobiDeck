#!/usr/bin/env bash
# Headless smoke test of a MobiDeck companion on macOS / Linux (CI, phase 7).
#
#   scripts/ci/smoke-unix.sh [--port 7799] [--require-pairing] [--timeout-ms MS] -- <command> [args…]
#
# Starts <command> (e.g. "<App>.app/Contents/MacOS/MobiDeck Beta" --headless start --port 7799 --no-os)
# with a temp MOBIDECK_HOME and free MOBIDECK_CAMERA_PORT / MOBIDECK_WEBCAM_HTTP_PORT, its stdout and
# stderr in <home>/companion.log; runs scripts/ci/smoke-client.mjs against --port (reading the
# pairing code from that log); stops the companion with SIGTERM (SIGKILL after 15 s); fails if the
# companion spawned osascript (--no-os must keep every OS edge off). The command must listen on --port:
# the script does not add it. Never uses port 7710 or the real ~/.mobideck.
# Exits 0 when every check passed, 1 otherwise, 2 on bad usage.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PORT=7799 REQUIRE_PAIRING=0 TIMEOUT_MS=120000

usage() { echo "usage: $0 [--port N] [--require-pairing] [--timeout-ms MS] -- <command> [args…]" >&2; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --port) [ $# -ge 2 ] || usage; PORT="$2"; shift 2 ;;
    --require-pairing) REQUIRE_PAIRING=1; shift ;;
    --timeout-ms) [ $# -ge 2 ] || usage; TIMEOUT_MS="$2"; shift 2 ;;
    --) shift; break ;;
    *) usage ;;
  esac
done
[ $# -ge 1 ] || usage
[[ "$PORT" =~ ^[0-9]+$ ]] || usage
if [ "$PORT" = 7710 ]; then echo "smoke: never port 7710 (the installed MobiDeck)" >&2; exit 2; fi

CLIENT="$ROOT/scripts/ci/smoke-client.mjs"
HOME_DIR="$(mktemp -d "${TMPDIR:-/tmp}/mobideck-smoke.XXXXXX")"
LOG="$HOME_DIR/companion.log"
CAMERA_PORT="$(node "$CLIENT" free-port)" || { echo "smoke: no free port" >&2; exit 1; }
WEBCAM_PORT="$(node "$CLIENT" free-port)" || { echo "smoke: no free port" >&2; exit 1; }

echo "smoke: $* (MOBIDECK_HOME=$HOME_DIR, camera ports $CAMERA_PORT / $WEBCAM_PORT)"
env -u MOBIDECK_PORT -u JAVA_TOOL_OPTIONS MOBIDECK_HOME="$HOME_DIR" \
  MOBIDECK_CAMERA_PORT="$CAMERA_PORT" MOBIDECK_WEBCAM_HTTP_PORT="$WEBCAM_PORT" "$@" >"$LOG" 2>&1 &
PID=$!

# osascript children would mean an OS edge ran despite --no-os (macOS privacy prompts in real use).
watch_children() {
  while kill -0 "$PID" 2>/dev/null; do
    pgrep -P "$PID" -l 2>/dev/null | grep -i osascript || true
    sleep 0.2
  done
}
WATCH_OUT="$HOME_DIR/children.txt"
watch_children >"$WATCH_OUT" &
WATCHER=$!

CLIENT_ARGS=(--port "$PORT" --log "$LOG" --pid "$PID" --timeout-ms "$TIMEOUT_MS")
[ "$REQUIRE_PAIRING" = 0 ] || CLIENT_ARGS+=(--require-pairing)
node "$CLIENT" "${CLIENT_ARGS[@]}"
RESULT=$?

if kill -0 "$PID" 2>/dev/null; then
  kill -TERM "$PID" 2>/dev/null
  for _ in $(seq 1 150); do kill -0 "$PID" 2>/dev/null || break; sleep 0.1; done
  if kill -0 "$PID" 2>/dev/null; then
    echo "FAIL: the companion ignored SIGTERM for 15 s (killed)"
    kill -KILL "$PID" 2>/dev/null
    RESULT=1
  else
    echo "ok: the companion stopped on SIGTERM"
  fi
else
  echo "FAIL: the companion was not running at the end of the smoke test"
  RESULT=1
fi
wait "$PID" 2>/dev/null
kill "$WATCHER" 2>/dev/null
wait "$WATCHER" 2>/dev/null
SPAWNED="$(sort -u "$WATCH_OUT")"
if [ -n "$SPAWNED" ]; then
  echo "FAIL: the companion spawned osascript despite --no-os: $SPAWNED"
  RESULT=1
else
  echo "ok: no osascript spawned"
fi

if [ "$RESULT" = 0 ]; then
  rm -rf "$HOME_DIR"
  echo "smoke: passed"
else
  echo "smoke: FAILED; companion log ($LOG):"
  sed 's/^/    /' "$LOG" | tail -n 60
fi
exit "$RESULT"

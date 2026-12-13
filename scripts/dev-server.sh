#!/usr/bin/env bash
# Starts ../rust-impl on 127.0.0.1:8150 with scratch data and media folders, in the background.
# Usage: scripts/dev-server.sh [scratch-dir]      start (creates test media on first run)
#        scripts/dev-server.sh stop [scratch-dir]  stop the server this script started
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SERVER_DIR="$(cd "$HERE/../../rust-impl" && pwd)"
PORT="${JFR_PORT:-8150}"

# Prints a process and all its descendants, children first.
tree() {
  local child
  for child in $(pgrep -P "$1" 2>/dev/null); do tree "$child"; done
  echo "$1"
}

if [ "${1:-}" = "stop" ]; then
  SCRATCH="${2:-${TMPDIR:-/tmp}/jfr-dev}"
  if [ ! -f "$SCRATCH/server.pid" ]; then
    echo "No server.pid in $SCRATCH"
    exit 0
  fi
  pid="$(cat "$SCRATCH/server.pid")"
  # After a crash or reboot the pid may belong to something else: only touch our start.sh.
  if ! ps -p "$pid" -o command= 2>/dev/null | grep -q "start.sh"; then
    echo "server.pid ($pid) is not a running start.sh; removing the stale file."
    rm -f "$SCRATCH/server.pid"
    exit 0
  fi
  # start.sh handles TERM only between its steps, so signal its whole process tree (trunk,
  # cargo, rustc or jf-server) directly.
  pids="$(tree "$pid")"
  kill $pids 2>/dev/null || true
  for _ in $(seq 1 30); do
    alive=""
    for p in $pids; do kill -0 "$p" 2>/dev/null && alive="$alive $p"; done
    [ -z "$alive" ] && break
    sleep 0.5
  done
  [ -n "$alive" ] && kill -KILL $alive 2>/dev/null && sleep 1
  if [ -f "$SCRATCH/server.pid" ] && ps -p "$(cat "$SCRATCH/server.pid")" -o command= 2>/dev/null | grep -q "start.sh"; then
  echo "A server started by this script is still running (pid $(cat "$SCRATCH/server.pid")); stop it first." >&2
  exit 1
fi
if curl -sf "http://127.0.0.1:$PORT/System/Info/Public" >/dev/null 2>&1; then
    echo "Something still answers on port $PORT; server.pid kept." >&2
    exit 1
  fi
  rm -f "$SCRATCH/server.pid"
  echo "Stopped."
  exit 0
fi

SCRATCH="${1:-${TMPDIR:-/tmp}/jfr-dev}"
mkdir -p "$SCRATCH/data"
# Media is generated into a temporary folder and only moved into place once complete, so a
# failed or interrupted run is redone next time instead of leaving a half-made library.
if [ -d "$SCRATCH/media" ] && [ ! -f "$SCRATCH/media/.complete" ]; then
  echo "$SCRATCH/media exists but wasn't made by this script; refusing to replace it." >&2
  echo "Use another scratch folder, or delete $SCRATCH/media yourself." >&2
  exit 1
fi
if [ ! -f "$SCRATCH/media/.complete" ]; then
  rm -rf "$SCRATCH/media.partial"
  "$HERE/make-test-media.sh" "$SCRATCH/media.partial"
  touch "$SCRATCH/media.partial/.complete"
  mv "$SCRATCH/media.partial" "$SCRATCH/media"
fi

if [ -f "$SCRATCH/server.pid" ] && ps -p "$(cat "$SCRATCH/server.pid")" -o command= 2>/dev/null | grep -q "start.sh"; then
  echo "A server started by this script is still running (pid $(cat "$SCRATCH/server.pid")); stop it first." >&2
  exit 1
fi
if curl -sf "http://127.0.0.1:$PORT/System/Info/Public" >/dev/null 2>&1; then
  echo "Something already answers on port $PORT; not starting another server." >&2
  exit 1
fi

cd "$SERVER_DIR"
nohup ./start.sh --host 127.0.0.1 --port "$PORT" \
  --data-dir "$SCRATCH/data" --media "$SCRATCH/media" > "$SCRATCH/server.log" 2>&1 &
echo $! > "$SCRATCH/server.pid"

for _ in $(seq 1 600); do
  if [ -f "$SCRATCH/server.pid" ] && ps -p "$(cat "$SCRATCH/server.pid")" -o command= 2>/dev/null | grep -q "start.sh"; then
  echo "A server started by this script is still running (pid $(cat "$SCRATCH/server.pid")); stop it first." >&2
  exit 1
fi
if curl -sf "http://127.0.0.1:$PORT/System/Info/Public" >/dev/null 2>&1; then
    echo "Server up on http://127.0.0.1:$PORT (pid $(cat "$SCRATCH/server.pid"), log $SCRATCH/server.log)"
    exit 0
  fi
  sleep 1
done
echo "Server did not come up; see $SCRATCH/server.log" >&2
exit 1

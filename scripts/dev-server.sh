#!/usr/bin/env bash
# Starts ../rust-impl on 127.0.0.1:8150 with scratch data and media folders, in the background.
# Usage: scripts/dev-server.sh [scratch-dir]      start (creates test media on first run)
#        scripts/dev-server.sh stop [scratch-dir]  stop the server this script started
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SERVER_DIR="$(cd "$HERE/../../rust-impl" && pwd)"
PORT="${JFR_PORT:-8150}"

if [ "${1:-}" = "stop" ]; then
  SCRATCH="${2:-${TMPDIR:-/tmp}/jfr-dev}"
  if [ -f "$SCRATCH/server.pid" ]; then
    pid="$(cat "$SCRATCH/server.pid")"
    kill "$pid" 2>/dev/null || true  # start.sh stops jf-server on TERM
    for _ in $(seq 1 30); do
      kill -0 "$pid" 2>/dev/null || break
      sleep 0.5
    done
    rm -f "$SCRATCH/server.pid"
    echo "Stopped."
  else
    echo "No server.pid in $SCRATCH"
  fi
  exit 0
fi

SCRATCH="${1:-${TMPDIR:-/tmp}/jfr-dev}"
mkdir -p "$SCRATCH/data" "$SCRATCH/media"
if [ -z "$(ls -A "$SCRATCH/media")" ]; then
  "$HERE/make-test-media.sh" "$SCRATCH/media"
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
  if curl -sf "http://127.0.0.1:$PORT/System/Info/Public" >/dev/null 2>&1; then
    echo "Server up on http://127.0.0.1:$PORT (pid $(cat "$SCRATCH/server.pid"), log $SCRATCH/server.log)"
    exit 0
  fi
  sleep 1
done
echo "Server did not come up; see $SCRATCH/server.log" >&2
exit 1

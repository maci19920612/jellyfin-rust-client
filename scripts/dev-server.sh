#!/usr/bin/env bash
# Starts ../rust-impl on 127.0.0.1:8150 with scratch data and media folders, in the background.
# Usage: scripts/dev-server.sh [scratch-dir]      start (creates test media on first run)
#        scripts/dev-server.sh stop [scratch-dir]  stop the server this script started
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SERVER_DIR="$(cd "$HERE/../../rust-impl" && pwd)"
PORT="${JFR_PORT:-8150}"

if [ "${1:-}" = "stop" ]; then MODE=stop; shift; else MODE=start; fi
SCRATCH="${1:-${TMPDIR:-/tmp}/jfr-dev}"
mkdir -p "$SCRATCH"
SCRATCH="$(cd "$SCRATCH" && pwd)"
PIDFILE="$SCRATCH/server.pid"

# True if $1 is the start.sh this script launched for this scratch folder.
ours() {
  ps -p "$1" -o command= 2>/dev/null | grep -F -- "--data-dir $SCRATCH/data" | grep -q "start.sh"
}


if [ "$MODE" = stop ]; then
  if [ ! -f "$PIDFILE" ]; then
    echo "No server.pid in $SCRATCH"
    exit 0
  fi
  pid="$(cat "$PIDFILE")"
  if ! ours "$pid"; then
    echo "server.pid ($pid) is not this folder's start.sh; removing the stale file."
    rm -f "$PIDFILE"
    exit 0
  fi
  # start.sh runs in its own process group (see below), so signal the whole group: trunk, cargo,
  # rustc and jf-server go with it, however far start.sh got.
  kill -TERM -- "-$pid" 2>/dev/null || true
  for _ in $(seq 1 30); do
    pgrep -g "$pid" >/dev/null 2>&1 || break
    sleep 0.5
  done
  if pgrep -g "$pid" >/dev/null 2>&1; then
    kill -KILL -- "-$pid" 2>/dev/null || true
    sleep 1
  fi
  if curl -sf "http://127.0.0.1:$PORT/System/Info/Public" >/dev/null 2>&1; then
    echo "Something still answers on port $PORT; server.pid kept." >&2
    exit 1
  fi
  rm -f "$PIDFILE"
  echo "Stopped."
  exit 0
fi

# One start at a time per scratch folder, from media generation until the server answers.
LOCK="$SCRATCH/start.lock"
if ! mkdir "$LOCK" 2>/dev/null; then
  if kill -0 "$(cat "$LOCK/pid" 2>/dev/null)" 2>/dev/null; then
    echo "Another dev-server.sh is starting this folder (pid $(cat "$LOCK/pid")); wait for it." >&2
    exit 1
  fi
  rm -rf "$LOCK" && mkdir "$LOCK"
fi
echo $$ > "$LOCK/pid"
trap 'rm -rf "$LOCK"' EXIT

if [ -f "$PIDFILE" ] && ours "$(cat "$PIDFILE")"; then
  echo "A server started by this script is still running (pid $(cat "$PIDFILE")); stop it first." >&2
  exit 1
fi
if curl -sf "http://127.0.0.1:$PORT/System/Info/Public" >/dev/null 2>&1; then
  echo "Something already answers on port $PORT; not starting another server." >&2
  exit 1
fi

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

cd "$SERVER_DIR"
set -m  # start.sh gets its own process group, which `stop` signals as a whole
nohup ./start.sh --host 127.0.0.1 --port "$PORT" \
  --data-dir "$SCRATCH/data" --media "$SCRATCH/media" > "$SCRATCH/server.log" 2>&1 &
echo $! > "$PIDFILE"
set +m

# No time limit: a first release build can take a long while. Give up only if start.sh exits.
waited=0
while true; do
  if curl -sf "http://127.0.0.1:$PORT/System/Info/Public" >/dev/null 2>&1; then
    echo "Server up on http://127.0.0.1:$PORT (pid $(cat "$PIDFILE"), log $SCRATCH/server.log)"
    exit 0
  fi
  if ! kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    echo "start.sh exited; see $SCRATCH/server.log" >&2
    exit 1
  fi
  sleep 1
  waited=$((waited + 1))
  [ $((waited % 60)) -eq 0 ] && echo "Still building or starting ($waited s); log: $SCRATCH/server.log"
done

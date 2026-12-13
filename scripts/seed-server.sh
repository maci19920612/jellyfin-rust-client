#!/usr/bin/env bash
# Completes the startup wizard (admin/admin) and adds the Movies and Shows libraries, with the
# online metadata providers off so the test titles stay as they are.
# Usage: scripts/seed-server.sh [scratch-dir]
set -euo pipefail

SCRATCH="${1:-${TMPDIR:-/tmp}/jfr-dev}"
MEDIA="$(cd "$SCRATCH/media" && pwd)"
BASE="http://127.0.0.1:${JFR_PORT:-8150}"
AUTH='MediaBrowser Client="seed-script", Device="cli", DeviceId="seed-script", Version="1"'
JSON=(-H "Content-Type: application/json")

if curl -sf "$BASE/Startup/Configuration" >/dev/null 2>&1; then
  # Each step may already be done by an earlier, interrupted run; keep going to Complete.
  curl -sf -X POST "$BASE/Startup/Configuration" "${JSON[@]}" \
    -d '{"UICulture":"en-US","MetadataCountryCode":"US","PreferredMetadataLanguage":"en"}' || true
  curl -sf -X POST "$BASE/Startup/User" "${JSON[@]}" -d '{"Name":"admin","Password":"admin"}' \
    || echo "The first user already exists; continuing."
  curl -sf -X POST "$BASE/Startup/Complete"
  echo "Startup wizard completed."
fi

TOKEN="$(curl -sf -X POST "$BASE/Users/AuthenticateByName" "${JSON[@]}" -H "Authorization: $AUTH" \
  -d '{"Username":"admin","Pw":"admin"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["AccessToken"])')"
H=(-H "Authorization: $AUTH, Token=\"$TOKEN\"")

existing="$(curl -sf "$BASE/Library/VirtualFolders" "${H[@]}")"
add_library() { # add_library <name> <collectionType> <folder>
  if echo "$existing" | python3 -c 'import json,sys; sys.exit(0 if sys.argv[1] in [f.get("Name") for f in json.load(sys.stdin)] else 1)' "$1"; then
    echo "Library $1 exists."
    return
  fi
  local options='{"LibraryOptions":{"DisabledMetadataFetchers":["TheMovieDb","TVMaze"],"DisabledImageFetchers":["TheMovieDb","TVMaze"]}}'
  curl -sf -X POST "$BASE/Library/VirtualFolders?name=$1&collectionType=$2&refreshLibrary=false&paths=$(python3 -c 'import sys,urllib.parse; print(urllib.parse.quote(sys.argv[1]))' "$MEDIA/$3")" \
    "${H[@]}" "${JSON[@]}" -d "$options"
  echo "Library $1 added."
}
add_library Movies movies Movies
add_library Shows tvshows Shows
# A scan started by the first library can miss the second one, so rescan everything once.
curl -sf -X POST "$BASE/Library/Refresh" "${H[@]}"

USER_ID="$(curl -sf "$BASE/Users/Me" "${H[@]}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Id"])')"
for _ in $(seq 1 120); do
  count="$(curl -sf "$BASE/Users/$USER_ID/Items?Recursive=true&IncludeItemTypes=Movie,Episode" "${H[@]}" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["TotalRecordCount"])')"
  if [ "$count" -ge 5 ]; then
    echo "Scan finished: $count movies and episodes."
    exit 0
  fi
  sleep 1
done
echo "Scan did not finish in time (found $count items)." >&2
exit 1

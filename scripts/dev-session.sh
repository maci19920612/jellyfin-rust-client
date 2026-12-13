#!/usr/bin/env bash
# Signs in to the dev server through the API and stores the session in a scratch app data folder,
# so an on-screen test can start signed in. (UI automation can't type into password fields.)
# Usage: scripts/dev-session.sh <app-data-dir> [user] [password]   — run while the app is closed.
set -euo pipefail

DATA="${1:?usage: dev-session.sh <app-data-dir> [user] [password]}"
USER_NAME="${2:-admin}"
PASSWORD="${3:-admin}"
BASE="http://127.0.0.1:${JFR_PORT:-8150}"
DB="$DATA/db/app.db"
[ -f "$DB" ] || { echo "No database at $DB: start the app once with -Pjfr.dataDir=$DATA first." >&2; exit 1; }

RESULT="$(curl -sf -X POST "$BASE/Users/AuthenticateByName" -H "Content-Type: application/json" \
  -H 'Authorization: MediaBrowser Client="dev-session", Device="cli", DeviceId="dev-session", Version="1"' \
  -d "$(python3 -c 'import json,sys; print(json.dumps({"Username": sys.argv[1], "Pw": sys.argv[2]}))' "$USER_NAME" "$PASSWORD")")"
python3 - "$DB" "$BASE" "$RESULT" <<'PY'
import json, sqlite3, sys
db, base, result = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])
con = sqlite3.connect(db)
con.execute("DELETE FROM session")
con.execute(
    "INSERT INTO session (id, serverUrl, serverId, userId, userName, token) VALUES (0, ?, ?, ?, ?, ?)",
    (base, result["ServerId"], result["User"]["Id"], result["User"]["Name"], result["AccessToken"]),
)
con.commit()
print(f"Stored session for {result['User']['Name']} on {base}")
PY

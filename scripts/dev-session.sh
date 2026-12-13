#!/usr/bin/env bash
# Signs in to the dev server through the API and stores the session in a scratch app data folder,
# so an on-screen test can start signed in. (UI automation can't type into password fields.)
# Usage: [JFR_PASS=<password>] scripts/dev-session.sh <app-data-dir> [user]   — run while the app is closed.
# The password comes from JFR_PASS (default admin), never an argument, so ps never shows it.
set -euo pipefail

DATA="${1:?usage: [JFR_PASS=<password>] dev-session.sh <app-data-dir> [user]}"
USER_NAME="${2:-admin}"
PASSWORD="${JFR_PASS:-admin}"
BASE="http://127.0.0.1:${JFR_PORT:-8150}"
DB="$DATA/db/app.db"
[ -f "$DB" ] || { echo "No database at $DB: start the app once with -Pjfr.dataDir=$DATA first." >&2; exit 1; }

# Credentials and the token travel through the environment and stdin, never on a command line
# (other local users could read those with ps).
RESULT="$(JFR_USER="$USER_NAME" JFR_PASS="$PASSWORD" python3 -c 'import json, os; print(json.dumps({"Username": os.environ["JFR_USER"], "Pw": os.environ["JFR_PASS"]}))' |
  curl -sf -X POST "$BASE/Users/AuthenticateByName" -H "Content-Type: application/json" \
    -H 'Authorization: MediaBrowser Client="dev-session", Device="cli", DeviceId="dev-session", Version="1"' \
    --data-binary @-)"
printf '%s' "$RESULT" | python3 -c '
import json, sqlite3, sys
db, base = sys.argv[1], sys.argv[2]
result = json.load(sys.stdin)
con = sqlite3.connect(db)
con.execute("DELETE FROM session")
con.execute(
    "INSERT INTO session (id, serverUrl, serverId, userId, userName, token) VALUES (0, ?, ?, ?, ?, ?)",
    (base, result["ServerId"], result["User"]["Id"], result["User"]["Name"], result["AccessToken"]),
)
con.commit()
print("Stored session for", result["User"]["Name"], "on", base)
' "$DB" "$BASE"

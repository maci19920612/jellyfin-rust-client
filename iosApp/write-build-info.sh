#!/usr/bin/env bash
# Xcode build phase: writes build-info.properties into the app bundle on every build
# without forcing Kotlin/Swift recompilation. The phase names the file as its output, so Xcode signs the app
# again when it changed: with the old signature a device refuses the app.
set -euo pipefail

REPO_ROOT="$SRCROOT/.."
OUT_DIR="$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH"
OUT_FILE="$OUT_DIR/build-info.properties"

mkdir -p "$OUT_DIR"

OVERRIDE_COMMIT="$(printf '%s' "${APP_BUILD_COMMIT:-}" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
if [ -n "$OVERRIDE_COMMIT" ]; then
  COMMIT="$OVERRIDE_COMMIT"
# A file, not a folder, in a worktree. Without either, git would name a commit of a repository around this folder.
elif [ -e "$REPO_ROOT/.git" ] && COMMIT="$(git -C "$REPO_ROOT" rev-parse --short HEAD 2>/dev/null)" && [ -n "$COMMIT" ]; then
  :
else
  COMMIT="unknown"
fi

case "$(printf '%s' "${APP_BUILD_DIRTY:-}" | tr '[:upper:]' '[:lower:]' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')" in
  true|1) DIRTY="true" ;;
  false|0) DIRTY="false" ;;
  *)
    if [ "$COMMIT" = "unknown" ] || [ ! -e "$REPO_ROOT/.git" ]; then
      DIRTY="false"
    elif [ -n "$(git --no-optional-locks -C "$REPO_ROOT" status --porcelain 2>/dev/null)" ]; then
      DIRTY="true"
    else
      DIRTY="false"
    fi
    ;;
esac

NEW_CONTENT="$(printf 'commit=%s\ndirty=%s\n' "$COMMIT" "$DIRTY")"
if [ ! -f "$OUT_FILE" ] || [ "$(cat "$OUT_FILE")" != "$NEW_CONTENT" ]; then
  printf '%s\n' "$NEW_CONTENT" > "$OUT_FILE"
fi

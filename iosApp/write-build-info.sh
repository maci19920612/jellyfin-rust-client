#!/usr/bin/env bash
# Xcode build phase: writes build-info.properties into the app bundle and syncs CFBundleShortVersionString
# from gradle.properties (the single place the version is written down).
set -euo pipefail

REPO_ROOT="$SRCROOT/.."
OUT_DIR="$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH"
OUT_FILE="$OUT_DIR/build-info.properties"
PLIST="$TARGET_BUILD_DIR/$INFOPLIST_PATH"

mkdir -p "$OUT_DIR"

OVERRIDE_COMMIT="$(printf '%s' "${APP_BUILD_COMMIT:-}" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
if [ -n "$OVERRIDE_COMMIT" ]; then
  COMMIT="$OVERRIDE_COMMIT"
elif COMMIT="$(git -C "$REPO_ROOT" rev-parse --short HEAD 2>/dev/null)" && [ -n "$COMMIT" ]; then
  :
else
  COMMIT="unknown"
fi

case "$(printf '%s' "${APP_BUILD_DIRTY:-}" | tr '[:upper:]' '[:lower:]' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')" in
  true|1) DIRTY="true" ;;
  false|0) DIRTY="false" ;;
  *)
    if [ "$COMMIT" = "unknown" ]; then
      DIRTY="false"
    elif [ -n "$(git -C "$REPO_ROOT" status --porcelain 2>/dev/null)" ]; then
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

VERSION="$(grep -E '^app\.version=' "$REPO_ROOT/gradle.properties" | head -n 1 | cut -d= -f2- | tr -d '\r' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
if [ -n "$VERSION" ] && [ -f "$PLIST" ]; then
  /usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $VERSION" "$PLIST" 2>/dev/null \
    || /usr/libexec/PlistBuddy -c "Add :CFBundleShortVersionString string $VERSION" "$PLIST"
fi

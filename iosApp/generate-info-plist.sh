#!/usr/bin/env bash
# Xcode build phase: copies Info.plist into TARGET_TEMP_DIR and sets CFBundleShortVersionString
# from gradle.properties (the single place the version is written down) before ProcessInfoPlistFile runs.
set -euo pipefail

REPO_ROOT="$SRCROOT/.."
SRC_PLIST="$SRCROOT/iosApp/Info.plist"
OUT_PLIST="$TARGET_TEMP_DIR/Info.plist"

mkdir -p "$TARGET_TEMP_DIR"
cp "$SRC_PLIST" "$OUT_PLIST"

VERSION="$(grep -E '^app\.version=' "$REPO_ROOT/gradle.properties" | head -n 1 | cut -d= -f2- | tr -d '\r' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
if [ -z "$VERSION" ]; then
  echo "error: app.version not found in gradle.properties" >&2
  exit 1
fi

/usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $VERSION" "$OUT_PLIST" 2>/dev/null \
  || /usr/libexec/PlistBuddy -c "Add :CFBundleShortVersionString string $VERSION" "$OUT_PLIST"

#!/usr/bin/env bash
# Xcode build phase: copies Info.plist into TARGET_TEMP_DIR and sets CFBundleShortVersionString
# from gradle.properties (the single place the version is written down) before ProcessInfoPlistFile runs.
set -euo pipefail

REPO_ROOT="$SRCROOT/.."
SRC_PLIST="$SRCROOT/iosApp/Info.plist"
OUT_PLIST="$TARGET_TEMP_DIR/Info.plist"

VERSION="$(grep -E '^app\.version=' "$REPO_ROOT/gradle.properties" | head -n 1 | cut -d= -f2- | tr -d '\r' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//' || true)"
if [ -z "$VERSION" ]; then
  echo "error: app.version not found in gradle.properties" >&2
  exit 1
fi
if ! [[ "$VERSION" =~ ^[0-9]+(\.[0-9]+){0,2}$ ]]; then
  echo "error: invalid app.version '$VERSION' in gradle.properties (expected digits separated by dots, e.g. 1.0.0)" >&2
  exit 1
fi

mkdir -p "$TARGET_TEMP_DIR"
TMP_PLIST="$(mktemp "$TARGET_TEMP_DIR/Info.plist.XXXXXX")"
trap 'rm -f "$TMP_PLIST"' EXIT

cp "$SRC_PLIST" "$TMP_PLIST"
/usr/bin/plutil -replace CFBundleShortVersionString -string "$VERSION" "$TMP_PLIST"
mv -f "$TMP_PLIST" "$OUT_PLIST"
trap - EXIT

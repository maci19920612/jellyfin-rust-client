#!/usr/bin/env bash
# Xcode build phase: copies the staged libmpv frameworks into the app and signs them as the app is signed.
set -euo pipefail

SOURCE="$SRCROOT/mpv-dist/$PLATFORM_NAME"
TARGET="$TARGET_BUILD_DIR/$FRAMEWORKS_FOLDER_PATH"
mkdir -p "$TARGET"
for framework in "$SOURCE"/*.framework; do
  rsync -a --delete --exclude Headers --exclude Modules "$framework" "$TARGET/"
  codesign --force --sign "${EXPANDED_CODE_SIGN_IDENTITY:--}" --timestamp=none "$TARGET/$(basename "$framework")"
done

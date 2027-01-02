#!/usr/bin/env bash
# Stages the bundled libmpv for iOS into <dist-dir>/<iphoneos|iphonesimulator>/*.framework (run by :shared:prepareIosMpv).
# Usage: prepare-ios-mpv.sh <dist-dir> <download-dir>
set -euo pipefail

DIST="${1:?usage: prepare-ios-mpv.sh <dist-dir> <download-dir>}"
DOWNLOADS="${2:?usage: prepare-ios-mpv.sh <dist-dir> <download-dir>}"

# media-kit libmpv-darwin-build v0.7.3, "video-default" (mpv 0.36.0, FFmpeg 6.0, LGPL): what the macOS app bundles.
NAME=libmpv-xcframeworks_v0.7.3_ios-universal-video-default
URL="https://github.com/media-kit/libmpv-darwin-build/releases/download/v0.7.3/$NAME.tar.gz"
SHA=28b528c872ca0886f1a29e8c82eb25a89c0ba86c094f2bd013b4416ad3fceba8

# CI restores <dist> from its cache, keyed by this script, and says so: nothing to do then.
# (Gradle runs this script on a fresh checkout all the same, as it has no record of what it staged.)
if [[ "${JFR_MPV_CACHED:-}" == true && -f "$DIST/iphoneos/Mpv.framework/Mpv" && -f "$DIST/iphonesimulator/Mpv.framework/Mpv" ]]; then
  echo "libmpv for iOS restored from the cache in $DIST"
  exit 0
fi

sha256() { shasum -a 256 "$1" | awk '{ print $1 }'; }

archive="$DOWNLOADS/$NAME.tar.gz"
mkdir -p "$DOWNLOADS"
if [[ ! -f "$archive" || "$(sha256 "$archive")" != "$SHA" ]]; then
  curl -fsSL --retry 3 -o "$archive.tmp" "$URL"
  mv "$archive.tmp" "$archive"
fi
actual="$(sha256 "$archive")"
if [[ "$actual" != "$SHA" ]]; then
  rm -f "$archive"
  echo "SHA-256 mismatch for $URL: expected $SHA, got $actual" >&2
  exit 1
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
tar -xzf "$archive" -C "$work"

stage() { # <sdk> <xcframework slice>
  local out="$DIST/$1" framework name binary
  rm -rf "$out"
  mkdir -p "$out"
  for framework in "$work/$NAME"/*.xcframework/"$2"/*.framework; do
    name="$(basename "$framework" .framework)"
    cp -R "$framework" "$out/"
    binary="$out/$name.framework/$name"
    chmod u+w "$binary"
    # Drop the build machine's rpaths; the app's own one finds the frameworks next to each other.
    otool -l "$binary" | awk '$1 == "cmd" && $2 == "LC_RPATH" { getline; getline; print $2 }' | sort -u | while read -r rpath; do
      while install_name_tool -delete_rpath "$rpath" "$binary" 2>/dev/null; do :; done
    done
    if otool -L "$binary" | grep -v ':$' | awk '{ print $1 }' | grep -vE '^(@rpath/|/usr/lib/|/System/Library/)'; then
      echo "$name links a library outside the bundle (listed above)" >&2
      exit 1
    fi
    codesign --force --sign - "$out/$name.framework" 2>/dev/null # the app's build signs its copy again
  done
  if [[ ! -f "$out/Mpv.framework/Mpv" ]]; then echo "Mpv.framework is missing after staging" >&2; exit 1; fi
}

stage iphoneos ios-arm64
stage iphonesimulator ios-arm64_x86_64-simulator
echo "libmpv for iOS staged in $DIST"

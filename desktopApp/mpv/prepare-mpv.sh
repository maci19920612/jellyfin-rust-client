#!/usr/bin/env bash
# Stages the bundled libmpv for one platform into <dist-dir>/<platform>/ (run by :desktopApp:prepareMpv).
# Usage: prepare-mpv.sh <macos-arm64|macos-x64|windows-x64|windows-arm64|linux-x64|linux-arm64> <dist-dir> <download-dir>
set -euo pipefail

PLATFORM="${1:?usage: prepare-mpv.sh <platform> <dist-dir> <download-dir>}"
DIST="${2:?usage: prepare-mpv.sh <platform> <dist-dir> <download-dir>}"
DOWNLOADS="${3:?usage: prepare-mpv.sh <platform> <dist-dir> <download-dir>}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SOURCES="$HERE/mpv-sources.properties"
OUT="$DIST/$PLATFORM"

# CI restores the macOS folder from its cache, keyed by this script and the pins, and says so: nothing to do then.
# (Gradle runs this script on a fresh checkout all the same, as it has no record of what it staged.)
if [[ "${JFR_MPV_CACHED:-}" == true && "$PLATFORM" == macos-* && -f "$OUT/libmpv.dylib" ]]; then
  echo "libmpv for $PLATFORM restored from the cache in $OUT"
  exit 0
fi

prop() { awk -F= -v key="$1" '$1 == key { sub(/^[^=]*=/, ""); print; exit }' "$SOURCES"; }

sha256() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | awk '{ print $1 }'; else shasum -a 256 "$1" | awk '{ print $1 }'; fi
}

# Downloads the pinned archive (once) and prints its path; fails unless its SHA-256 matches.
fetch() {
  local url sha file actual
  url="$(prop "$PLATFORM.url")"
  sha="$(prop "$PLATFORM.sha256")"
  if [[ -z "$url" || -z "$sha" ]]; then echo "No pinned archive for $PLATFORM in $SOURCES" >&2; exit 1; fi
  mkdir -p "$DOWNLOADS"
  file="$DOWNLOADS/$(basename "$url")"
  if [[ ! -f "$file" || "$(sha256 "$file")" != "$sha" ]]; then
    curl -fsSL --retry 3 -o "$file.tmp" "$url"
    mv "$file.tmp" "$file"
  fi
  actual="$(sha256 "$file")"
  if [[ "$actual" != "$sha" ]]; then
    rm -f "$file"
    echo "SHA-256 mismatch for $url: expected $sha, got $actual" >&2
    exit 1
  fi
  echo "$file"
}

fresh_out() { rm -rf "$OUT"; mkdir -p "$OUT"; }

case "$PLATFORM" in
  macos-arm64 | macos-x64)
    archive="$(fetch)"
    work="$(mktemp -d)"
    trap 'rm -rf "$work"' EXIT
    tar -xzf "$archive" -C "$work"
    fresh_out
    find "$work" -name '*.dylib' -type f -exec cp {} "$OUT/" \;
    for lib in "$OUT"/*.dylib; do
      chmod u+w "$lib"
      # Replace every rpath (the build machine's /nix/store paths among them) with the library's own folder.
      otool -l "$lib" | awk '$1 == "cmd" && $2 == "LC_RPATH" { getline; getline; print $2 }' | while read -r rpath; do
        install_name_tool -delete_rpath "$rpath" "$lib" 2>/dev/null
      done
      install_name_tool -add_rpath @loader_path "$lib" 2>/dev/null
      # Every dependency must come from this folder or from macOS itself.
      if otool -L "$lib" | tail -n +2 | awk '{ print $1 }' | grep -vE '^(@rpath/|/usr/lib/|/System/Library/)'; then
        echo "$lib links a library outside the bundle (listed above)" >&2
        exit 1
      fi
      codesign --force --sign - "$lib" 2>/dev/null
    done
    ;;
  windows-x64 | windows-arm64)
    archive="$(fetch)"
    fresh_out
    unzip -o -j -q "$archive" libmpv-2.dll LICENSE.LGPL -d "$OUT"
    ;;
  linux-x64 | linux-arm64)
    if [[ "$PLATFORM" == linux-x64 ]]; then docker_arch=amd64; else docker_arch=arm64; fi
    fresh_out
    docker build --platform "linux/$docker_arch" -t "jellyfin-rust-libmpv:$docker_arch" "$HERE/linux"
    docker run --rm --platform "linux/$docker_arch" --user "$(id -u):$(id -g)" -v "$OUT:/out" "jellyfin-rust-libmpv:$docker_arch"
    ;;
  *)
    echo "Unknown platform $PLATFORM" >&2
    exit 1
    ;;
esac

case "$PLATFORM" in
  macos-*) lib="$OUT/libmpv.dylib" ;;
  windows-*) lib="$OUT/libmpv-2.dll" ;;
  *) lib="$OUT/libmpv.so" ;;
esac
if [[ ! -f "$lib" ]]; then echo "$lib is missing after staging" >&2; exit 1; fi
echo "libmpv for $PLATFORM staged in $OUT"

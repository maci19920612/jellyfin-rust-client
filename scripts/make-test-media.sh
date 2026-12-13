#!/usr/bin/env bash
# Generates the small, deterministic test library used for manual testing.
# Usage: scripts/make-test-media.sh <media-dir>
set -euo pipefail

MEDIA="${1:?usage: make-test-media.sh <media-dir>}"
mkdir -p "$MEDIA"
FF=(ffmpeg -hide_banner -loglevel error -y)

srt() { # srt <file> <label> <count> <seconds-per-cue>
  local file="$1" label="$2" count="$3" step="$4" i start end
  : > "$file"
  for ((i = 0; i < count; i++)); do
    start=$((i * step)); end=$((start + step - 1))
    printf '%d\n00:%02d:%02d,000 --> 00:%02d:%02d,500\n%s line %d\n\n' \
      "$((i + 1))" $((start / 60)) $((start % 60)) $((end / 60)) $((end % 60)) "$label" "$((i + 1))" >> "$file"
  done
}

clip() { # clip <out> <WxH> <fps> <seconds> [extra ffmpeg args...]
  local out="$1" size="$2" fps="$3" secs="$4"; shift 4
  "${FF[@]}" -f lavfi -i "testsrc2=size=${size}:rate=${fps}:duration=${secs}" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=${secs}" \
    "$@" -map 0:v -map 1:a -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -b:a 96k "$out"
}

movie="$MEDIA/Movies/Test Movie (2020)"
mkdir -p "$movie"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
srt "$tmp/embedded.srt" "Embedded subtitle" 12 5
"${FF[@]}" -f lavfi -i "testsrc2=size=1280x720:rate=24:duration=60" \
  -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=60" -i "$tmp/embedded.srt" \
  -map 0:v -map 1:a -map 2:s -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -b:a 96k \
  -c:s srt -metadata:s:s:0 language=eng -metadata:s:s:0 title="English (embedded)" \
  "$movie/Test Movie (2020).mkv"
srt "$movie/Test Movie (2020).en.srt" "External subtitle" 12 5

perf="$MEDIA/Movies/Perf Clip (2021)"
mkdir -p "$perf"
clip "$perf/Perf Clip (2021).mp4" 1920x1080 30 60

show="$MEDIA/Shows/Test Show"
mkdir -p "$show/Season 01" "$show/Season 02"
clip "$show/Season 01/Test Show S01E01.mp4" 640x360 24 20
clip "$show/Season 01/Test Show S01E02.mp4" 640x360 24 20
clip "$show/Season 02/Test Show S02E01.mp4" 640x360 24 20

echo "Test media written to $MEDIA"

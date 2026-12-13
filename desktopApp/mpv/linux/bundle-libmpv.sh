#!/usr/bin/env bash
# Copies libmpv.so.2 and every library it loads into <out-dir>, except those the user's system must
# provide itself (the AppImage excludelist: glibc, the GL/EGL/GLX and DRM/GBM graphics stack, X11 and
# xcb, ALSA and PulseAudio, the C++ runtime), and sets each copy's RUNPATH to its own folder.
# Usage: bundle-libmpv.sh <out-dir>   (runs inside the Docker image built from ./Dockerfile)
set -euo pipefail

OUT="${1:?usage: bundle-libmpv.sh <out-dir>}"
mkdir -p "$OUT"
LIBMPV="$(find /usr/lib /lib -name libmpv.so.2 -print -quit 2>/dev/null)"
if [[ -z "$LIBMPV" ]]; then echo "libmpv.so.2 isn't installed" >&2; exit 1; fi

EXCLUDE='^(ld-linux[^.]*|libc|libm|libmvec|libdl|libpthread|librt|libresolv|libutil|libanl|libnsl|libBrokenLocale|libthread_db|libnss_[^.]*'
EXCLUDE+='|libGL|libGLX|libGLdispatch|libEGL|libOpenGL|libGLESv2|libglapi|libdrm|libgbm'
EXCLUDE+='|libX[^.]*|libxcb[^.]*|libasound|libpulse[^.]*|libstdc\+\+|libgcc_s)\.so'

cp -L "$LIBMPV" "$OUT/libmpv.so.2"
ldd "$LIBMPV" | awk '$2 == "=>" && $3 ~ /^\// { print $1, $3 }' | while read -r name path; do
  if [[ "$name" =~ $EXCLUDE ]]; then continue; fi
  cp -L "$path" "$OUT/$name"
done
for lib in "$OUT"/*.so*; do
  chmod u+w "$lib"
  patchelf --set-rpath '$ORIGIN' "$lib"
done
echo "Bundled $(find "$OUT" -name '*.so*' | wc -l) libraries into $OUT"

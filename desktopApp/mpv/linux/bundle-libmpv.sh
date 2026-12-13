#!/usr/bin/env bash
# Copies the installed libmpv (libmpv.so.1 or .so.2) into <out-dir> as libmpv.so, with every library
# it loads except those the user's system must provide itself: glibc, the GL/EGL/GLX and DRM/GBM
# graphics stack, X11 and xcb, ALSA and PulseAudio (from the AppImage excludelist). The C++ runtime
# (libstdc++, libgcc_s) is bundled, so systems with an older one still load it; a process that has
# already loaded its own keeps using that. Each copy's RUNPATH is set to its own folder.
# Usage: bundle-libmpv.sh <out-dir>   (runs inside the Docker image built from ./Dockerfile)
set -euo pipefail

OUT="${1:?usage: bundle-libmpv.sh <out-dir>}"
mkdir -p "$OUT"
LIBMPV="$(find /usr/lib /lib \( -name libmpv.so.1 -o -name libmpv.so.2 \) -print -quit 2>/dev/null)"
if [[ -z "$LIBMPV" ]]; then echo "libmpv isn't installed" >&2; exit 1; fi

EXCLUDE='^(ld-linux[^.]*|libc|libm|libmvec|libdl|libpthread|librt|libresolv|libutil|libanl|libnsl|libBrokenLocale|libthread_db|libnss_[^.]*'
EXCLUDE+='|libGL|libGLX|libGLdispatch|libEGL|libOpenGL|libGLESv2|libglapi|libdrm|libgbm'
EXCLUDE+='|libX[^.]*|libxcb[^.]*|libasound|libpulse[^.]*)\.so'

cp -L "$LIBMPV" "$OUT/libmpv.so"
ldd "$LIBMPV" | awk '$2 == "=>" && $3 ~ /^\// { print $1, $3 }' | while read -r name path; do
  if [[ "$name" =~ $EXCLUDE ]]; then continue; fi
  cp -L "$path" "$OUT/$name"
done
for lib in "$OUT"/*.so*; do
  chmod u+w "$lib"
  patchelf --set-rpath '$ORIGIN' "$lib"
done
for runtime in libstdc++.so.6 libgcc_s.so.1; do
  if [[ -f "$OUT/$runtime" ]]; then echo "Bundled the C++ runtime's $runtime"; fi
done
echo "Bundled $(find "$OUT" -name '*.so*' | wc -l) libraries into $OUT"

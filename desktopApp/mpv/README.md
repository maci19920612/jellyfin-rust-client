# Bundled libmpv

`./gradlew :desktopApp:prepareMpv` stages libmpv for the current OS and architecture into
`desktopApp/mpv-dist/<os>-<arch>/` (git-ignored). Compose's `appResourcesRootDir` points at
`mpv-dist`, so the libraries ship in every package and `./gradlew :desktopApp:run` finds them in
`compose.application.resources.dir`. `:shared:jvmTest` stages them too and passes the folder as
`jfr.mpv.dir`.

| Platform | Source | Staging |
| --- | --- | --- |
| macOS arm64, x64 | media-kit `libmpv-darwin-build` v0.7.3 `video-default` (mpv 0.36.0, LGPL, macOS 11+) | rpaths replaced by `@loader_path`, ad-hoc signed |
| Windows x64, arm64 | official mpv v0.42.0 `libmpv-*-lgpl.zip` | `libmpv-2.dll` and `LICENSE.LGPL` |
| Linux x64, arm64 | Debian `libmpv2` in `linux/Dockerfile` (pinned `debian:trixie` digest) | `linux/bundle-libmpv.sh`: the AppImage excludelist is left out, `RUNPATH=$ORIGIN` |

Archive URLs and SHA-256 sums are in `mpv-sources.properties`. The script needs `bash`, `curl`,
`tar`/`unzip` and, on Linux, Docker.

The bundled versions differ (0.36 on macOS, 0.40 on Linux, 0.42 on Windows), so the player avoids
commands whose arguments changed between them (for example `loadfile`'s options argument).

## Linux: glibc floor (open)

The bundle comes from Debian trixie (glibc 2.41) but uses the user's own glibc, libstdc++ and
libgcc_s, so it probably needs glibc 2.41 or newer: Debian 13, Ubuntu 25.04, Fedora 42 and later.
Older systems (Ubuntu 22.04/24.04, Debian 12) would fail to load it with "version GLIBC_2.xx not
found". To support them, build on an older baseline (for example a manylinux-style image) and
consider bundling libstdc++; that is for the packaging task to decide, after the check below.

## Linux check (plan Task 9, step 5)

Not run yet: Docker wasn't available on the development Mac when the player was built. The check:

1. `desktopApp/mpv/prepare-mpv.sh linux-arm64 <dist> <downloads>` (needs Docker).
2. Run `MpvSmokeTest` in a clean `eclipse-temurin:21` container with no libmpv installed, the
   staged `<dist>/linux-arm64` mounted, and `-Pjfr.mpvDir=<mounted folder>` (which skips
   `prepareMpv`). Expected: the test passes, not skipped.

Record the result here.

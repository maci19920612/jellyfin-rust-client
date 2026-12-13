# Bundled libmpv

`./gradlew :desktopApp:prepareMpv` stages libmpv for the current OS and architecture into
`desktopApp/mpv-dist/<os>-<arch>/` (git-ignored). Compose's `appResourcesRootDir` points at
`mpv-dist`, so the libraries ship in every package and `./gradlew :desktopApp:run` finds them in
`compose.application.resources.dir`.

Tests: `:shared:jvmTest` doesn't stage anything, so it runs offline and without Docker or bash. It
passes the staged folder as `jfr.mpv.dir`, and its libmpv tests skip when nothing is staged there.
`./gradlew :shared:mpvTest` stages libmpv and runs the libmpv tests (`player.mpv`) against it; there
they fail instead of skipping, so CI's package job should run it. `-Pjfr.mpvDir=<folder>` points
either task at a copy staged elsewhere and skips `prepareMpv`.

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
2. Run `./gradlew :shared:mpvTest -Pjfr.mpvDir=<mounted folder>` in a clean `eclipse-temurin:21`
   container with no libmpv installed and the staged `<dist>/linux-arm64` mounted. Expected: the
   tests pass (`mpvTest` fails rather than skips when the library is missing).

Record the result here.

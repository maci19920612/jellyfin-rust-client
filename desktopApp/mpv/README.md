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
| iOS device, simulator | media-kit `libmpv-darwin-build` v0.7.3 `ios-universal-video-default` xcframeworks (mpv 0.36.0, LGPL) | by `iosApp/mpv/prepare-ios-mpv.sh` into `iosApp/mpv-dist/`: rpaths removed, signed again with the app |
| Windows x64, arm64 | official mpv v0.42.0 `libmpv-*-lgpl.zip` | `libmpv-2.dll` and `LICENSE.LGPL` |
| Linux x64, arm64 | Ubuntu 22.04 `libmpv1` (mpv 0.34.1) in `linux/Dockerfile` (pinned `ubuntu:jammy` digest) | `linux/bundle-libmpv.sh`: copied as `libmpv.so` with its libraries, libstdc++ and libgcc_s included, minus glibc, graphics, X11 and audio; `RUNPATH=$ORIGIN` |

Archive URLs and SHA-256 sums are in `mpv-sources.properties`. The script needs `bash`, `curl`,
`tar`/`unzip` and, on Linux, Docker.

The bundled versions differ (0.34 on Linux, 0.36 on macOS, 0.42 on Windows), so the player avoids
commands whose arguments changed between them (for example `loadfile`'s options argument).

## Linux: glibc floor

**Minimum: glibc 2.35** (Ubuntu 22.04, Debian 12, Fedora 36 and later). The bundle is built on
Ubuntu 22.04 and uses the user's own glibc, so older systems fail to load it with "version
GLIBC_2.xx not found". Its libmpv (mpv 0.34.1, `libmpv.so.1`) has everything the player calls; the
software render API arrived in mpv 0.33. libstdc++ and libgcc_s are bundled, so a system with an
older C++ runtime still loads it; when the process has already loaded a newer one (same soname),
that one is used.

**Not built yet:** Docker isn't available on the development Mac, so neither the image nor this
floor has been checked (see below).

## Linux check (plan Task 9, step 5)

Not run yet: Docker wasn't available on the development Mac when the player was built. The check:

1. `desktopApp/mpv/prepare-mpv.sh linux-arm64 <dist> <downloads>` (needs Docker).
2. Run `./gradlew :shared:mpvTest -Pjfr.mpvDir=<mounted folder>` in a clean `eclipse-temurin:21`
   container with no libmpv installed and the staged `<dist>/linux-arm64` mounted. Expected: the
   tests pass (`mpvTest` fails rather than skips when the library is missing).

Record the result here.

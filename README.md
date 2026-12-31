# Jellyfin Rust client

A native client for Jellyfin-compatible media servers, built with Kotlin Multiplatform and
Compose Multiplatform. It is made for the server in `../rust-impl`, and because it speaks the
Jellyfin API it works with upstream Jellyfin too.

- Browse your libraries, continue watching, and play movies and episodes with a bundled libmpv.
- Download a movie, an episode, a season or a whole series, and play it with no connection.
  On Android and iOS downloads go on in the background and with the screen locked.
- Built to run on low-end machines: images at the size they are shown, paged lists, and
  downloads streamed to disk, never held in memory.

The desktop app (macOS, Windows, Linux) is the main target. Android is tested on a real device;
iOS builds but has not been run yet.

## Build and run

You need a JDK 17 or newer to run Gradle. The build downloads its own JDK 21 toolchain.

```bash
./gradlew :desktopApp:run                     # run the desktop app
./gradlew :shared:jvmTest                     # unit and Compose UI tests
./gradlew :androidApp:assembleDebug           # Android debug APK (needs SDK Platform 37.2)
```

For a server to test against, start `../rust-impl` on its own port with scratch folders:

```bash
./start.sh --host 127.0.0.1 --port 8150 --data-dir <scratch>/data --media <scratch>/media
```

## Packages

```bash
./gradlew :desktopApp:packageDistributionForCurrentOS          # .dmg, .msi or .deb
./gradlew :desktopApp:packageReleaseDistributionForCurrentOS   # the same, with a class-data archive for faster starts
```

The packages appear under `desktopApp/build/compose/binaries/`. Each one carries its own Java
runtime and libmpv, so users install nothing else. CI (`.github/workflows/ci.yml`) doesn't build
them: on every pull request it runs the tests and compiles the desktop, Android and iOS apps, on macOS.

## Where the app keeps its data

Everything the app stores, downloads included, stays in its private data folder:

| Platform | Folder |
| --- | --- |
| macOS | `~/Library/Application Support/JellyfinRust` |
| Windows | `%LOCALAPPDATA%\JellyfinRust` |
| Linux | `$XDG_DATA_HOME/jellyfin-rust` (default `~/.local/share/jellyfin-rust`) |
| Android | the app's internal storage |
| iOS | the app's Application Support folder, excluded from backups |

Downloads live in its `downloads` folder. Signing out keeps them; deleting them in the app
removes the files.

## App icon

The icon is the server's logo, copied from `../rust-impl/assets/logo.svg` to `branding/logo.svg`.
`python3 -I scripts/make-icons.py` renders it for the desktop packages and iOS (it needs
`rsvg-convert`); the Android launcher icon draws the same paths as a vector.

## Licences

The app itself has no licence chosen yet.

The desktop packages and the iOS app bundle libmpv and the FFmpeg libraries it uses, which are licensed under
the LGPL (version 2.1 or later), and a few libraries they depend on, each under its own licence.
They are linked dynamically and ship as separate files, so they can be replaced. Where each
build comes from is listed in `desktopApp/mpv/README.md`.

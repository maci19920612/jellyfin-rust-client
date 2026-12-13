# Desktop client with offline playback — design

Date: 2026-12-13. Status: approved by the user on 2026-12-13.

## Intent

A native client for the user's Jellyfin-compatible server (`../rust-impl`), written in Kotlin
Multiplatform with Compose Multiplatform. The project targets Desktop, Android and iOS, but the
current goal is the **desktop** client: Android and iOS are set up and must compile, and are not
run or tested yet (they can't be on this machine).

The headline feature is **offline playback**: the user picks a movie or a series, the client
downloads it into the app's private storage, and playing that item uses the local file. Two
constraints shape everything:

- **It must run on low-end devices.**
- **Everything is bundled.** Users install nothing: no VLC, no mpv, no Java.

## Goals (v1, desktop)

1. **Sign in.** Server URL, username and password. The session persists across restarts.
   Sign out.
2. **Browse.** Home (Continue Watching, then Latest per library), a library grid (movies or
   series), movie details, and series details (seasons, then episodes).
3. **Stream.** Play the original file straight from the server (`/Videos/{id}/stream?static=true`)
   through libmpv. No server-side transcoding: mpv plays every container and codec the
   library holds. Controls: play/pause, seek bar, volume, audio track, subtitle track
   (embedded and external), fullscreen, keyboard shortcuts. Resume from the saved position.
   Report start, progress and stop to the server so resume works across clients.
4. **Offline.**
   - Download a movie, an episode, a season, or a whole series. A series or season download
     covers every episode it has when the download is requested.
   - Downloads run in a queue, one at a time, with progress, pause, resume, cancel and delete.
     They survive an app restart and continue from where they stopped (HTTP Range).
   - Each download also saves the item's metadata, its poster (and the series and season
     posters), and its external subtitle files, so the offline library can be browsed and the
     subtitles still work.
   - A Downloads screen lists everything downloaded or in progress. Downloaded items are marked
     in the normal browse screens.
   - Playing a downloaded item **always** uses the local file, even when the server is
     reachable.
   - **Offline mode:** if the server can't be reached at startup or later, the app still opens,
     says it is offline, and shows the downloaded library, which plays normally.
   - Watch positions for downloaded items are stored locally and pushed to the server once it
     is reachable again (see "Progress sync").
5. **Bundled packages.** The desktop app is packaged with its own trimmed Java runtime and
   libmpv with all its dependencies, for macOS, Windows and Linux.
6. **Light on resources.** See "Performance".

## Non-goals (v1)

- Running or testing on Android and iOS. Their player is a placeholder that says playback is
  not supported yet. All non-player code lives in shared code, so it carries over later.
- Music, photos, books, Live TV, SyncPlay, admin screens, search, collections, favourites,
  trickplay previews, skip-intro, chapters.
- Server-side transcoding, and downloading a smaller transcoded copy. Downloads are the
  original file.
- Several servers or users at once. One server and one signed-in user at a time; downloads
  belong to that server and user.
- Encrypting downloaded files. They are kept in the app's private folder only.
- Code signing, notarisation, auto-update. These need the user's own certificates; later.

## Anti-goals (a failure even if it technically works)

- Asking the user to install anything.
- Jank or high memory use on modest hardware: full-size images, whole libraries loaded in one
  request, downloads buffered in memory, work on the UI thread.
- A partial or corrupt download ever being played as if it were complete.
- Writing anywhere outside the app's private data folder (no `~/Downloads`, no media folder).
- The app failing to start, or refusing to play downloads, because the server is unreachable.

## Constraints

- Verification happens only on this Mac (Apple Silicon M2, 8 GB). The packaging tool
  (`jpackage`) can't build for another OS, so Windows and Linux packages must be built on
  those systems: a CI workflow does that once a remote exists. Linux can be partly checked
  here in Docker.
- The test server is `../rust-impl` started with `./start.sh` on its own port, data and media
  folders. Test media is generated with `ffmpeg` (a short movie, a two-season series, an MKV
  with an embedded subtitle and an external `.srt`).
- The working rules in `CLAUDE.md`: manual testing of every change, unit and UI tests for
  every change, a review loop per feature, a commit per change.
- What the server offers (checked in `../rust-impl`):
  - Standard Jellyfin auth (`Authorization: MediaBrowser … Token="…"`).
  - Item DTOs with `MediaSources` (`Size`, `Container`, `MediaStreams`) and `UserData`
    (`PlaybackPositionTicks`, `Played`, `LastPlayedDate`).
  - `/Videos/{id}/stream` serves the original file and honours `Range`.
  - `/Sessions/Playing`, `/Sessions/Playing/Progress` and `/Sessions/Playing/Stopped`.
  - There is no `/Items/{id}/Download` route and no `/UserPlayedItems` route.

## Approaches

### Video player (the user's choice)

1. **libVLC via vlcj.** Plays everything, hardware decoding. Not chosen.
2. **libmpv, bundled — chosen by the user.** Plays everything, hardware decoding, small
   control API, LGPL builds are available for every desktop OS.
3. **JavaFX media.** Nothing to bundle, but no MKV or HEVC, so most downloaded originals
   would not play. Rejected.

### Getting mpv's picture into the Compose window (builder's call, recorded here)

- **a. Software render API → Compose canvas.** mpv renders each frame into a memory buffer
  we own, sized to the on-screen video area, and Compose draws that buffer. Works the same on
  macOS, Windows and Linux, so it can be verified on this Mac. Costs a CPU colour conversion
  and one copy per frame. Rendering at the on-screen size, not the video's size, keeps that
  cost bounded.
- **b. Native child window (`wid`).** mpv draws with the GPU straight into a native window
  embedded in the app. This is the cheapest option and best for low-end machines, but it works
  only on Windows and Linux/X11 (macOS AWT has no embeddable native view), and it can't be
  verified on this Mac.
- **c. OpenGL render API with an offscreen context and readback.** GPU scaling on every OS,
  but it needs an extra GL library and is the most complex.
- **d. A separate mpv process and window.** Fast, but it is not embedded and not libmpv.

**v1 uses (a)**, behind a `VideoSurface` interface. (b) is the planned follow-up for Windows
and Linux, done once there is a Windows or Linux machine to verify it on. A Linux container
with Xvfb can cover part of that check.

## Architecture

### Modules

This uses the AGP 9 layout, where the Android application lives in its own module:

- `shared/` — a KMP library (`com.android.kotlin.multiplatform.library`, Compose). Everything
  except the entry points lives here:
  - `commonMain`: API client, models, database, repositories, the download manager, view
    models, every screen, and the player UI with its `VideoPlayer` interface.
  - `desktopMain` (JVM): the libmpv player, the software video surface, desktop storage paths.
  - `androidMain` and `iosMain`: storage paths, a placeholder player, HTTP engines.
- `desktopApp/` — JVM entry point (`main`), window, native packaging, and staging of the
  libmpv binaries.
- `androidApp/` — Android application.
- `iosApp/` — Xcode project that embeds the shared framework.

### Libraries

| Library | Version |
| --- | --- |
| Kotlin | 2.5.0 |
| Compose Multiplatform | 1.13.0 |
| AGP | 9.5.x |
| Gradle | 9.9.x (wrapper) |
| Ktor client | 3.6 (OkHttp engine on desktop and Android, Darwin on iOS) |
| kotlinx.serialization | 1.13 |
| kotlinx.coroutines | 1.11 |
| Room | 2.8.5, with KSP 2.3.x and the bundled SQLite driver |
| Coil | 3.7 |
| JetBrains lifecycle-viewmodel-compose | 2.11 |
| JetBrains navigation-compose | 2.10 |
| JNA | 5.19 (desktop only) |

Wiring is manual: one `AppGraph` object builds the dependencies, with no DI framework.

### Private storage

An `AppDirs` expect/actual gives the root folder:

- macOS: `~/Library/Application Support/JellyfinRust`
- Windows: `%LOCALAPPDATA%\JellyfinRust`
- Linux: `$XDG_DATA_HOME/jellyfin-rust`, default `~/.local/share/jellyfin-rust`
- Android: `Context.filesDir`
- iOS: Application Support, excluded from backup

Layout inside the root:

```
db/app.db
downloads/<itemId>/media.<container>   (media.<container>.part while downloading)
downloads/<itemId>/subs/<index>.<ext>
images/<itemId>/primary.jpg            (posters for downloaded items, series and seasons)
cache/images/                          (Coil disk cache, size-capped)
```

### Data

- **API client** (Ktor + kotlinx.serialization, unknown JSON keys ignored). Calls:
  - `AuthenticateByName`, `UserViews`, `Items` (paged with `StartIndex`/`Limit`, explicit
    `Fields`, `ImageTypeLimit=1`), `Items/{id}`, `Shows/{id}/Seasons`, `Shows/{id}/Episodes`,
    `UserItems/Resume`, `Items/Latest`, and the three `Sessions/Playing*` calls.
  - URL builders for images (always with `fillWidth`/`fillHeight` and `quality`), streams and
    subtitles.
  - Every request carries the `Authorization` header with client name, device name, a
    persisted device id, version and token.
- **Room database.** Tables:
  - `session`: server URL, server id, user id, user name, token, device id.
  - `download`: item id, kind (movie/episode), series id, season id, title, metadata JSON,
    media source id, container, expected size, downloaded bytes, state (queued, downloading,
    paused, done, failed), error, created time.
  - `offline_container`: series and season metadata, so the offline library can be browsed.
  - `playback_position`: item id, position ticks, played, local update time, synced flag.
- **Repositories** combine the API and the database, and expose `Flow`s to view models.

### Download manager

- An app-wide single worker takes queued downloads in order, one at a time.
- Requesting a **series** or **season** fetches its episodes once and queues one download per
  episode, plus an `offline_container` row for the series and each season. An episode that is
  already downloaded or queued is not queued again.
- For each download:
  1. Fetch the item with its `MediaSources`.
  2. Check free space: expected size plus a 500 MB margin. If it doesn't fit, fail with
     "Not enough space".
  3. `GET /Videos/{id}/stream?static=true&mediaSourceId=…`. If a `.part` file exists, send
     `Range: bytes=<partSize>-`. A `200` reply instead of `206` means start over from zero.
  4. Stream to the `.part` file through a fixed 64 KB buffer. Write progress to the database
     and the UI at most twice a second.
  5. When the body ends, check that the file size equals the expected size. Only then rename
     `.part` to the final name, fetch the posters and external subtitles, and mark it `done`.
- Network errors retry three times with backoff, then the download goes to `failed` and the
  user can retry. A `404` fails immediately.
- **Pause** cancels the transfer and keeps the `.part` file. **Resume** re-queues it.
  **Cancel** and **delete** remove the files and the rows. Deleting a series deletes all its
  episodes.
- At startup, `downloading` rows become `queued` again and the worker starts.
- If a `done` row's file is missing on disk, the item counts as not downloaded.

### Playback

- **Choosing the source.** A `PlaybackSourceResolver` picks the local file if the download is
  `done` and the file exists. Otherwise it picks the stream URL if the server is reachable;
  mpv gets the token through its `http-header-fields` option, not in the URL. If neither
  works: "Not available offline".
- **Start position.** For a downloaded item, the newer of the local position and the server's
  position, compared by `LastPlayedDate` against the local update time. For a streamed item,
  the server's position.
- **Reporting.** Online: start, progress every 10 s, and stop, to the server. For downloaded
  items, the position is also stored locally every 10 s and on stop.
- **Progress sync.** When the server becomes reachable, each unsynced local position whose
  local update time is newer than the server's `LastPlayedDate` for that item is sent as a
  `Sessions/Playing/Stopped` report, then marked synced. The newest write wins.
- **Desktop player (`MpvPlayer`, JNA).**
  - Options: `vo=libmpv`, `hwdec=auto-copy-safe`, `config=no`, `osc=no`,
    `input-default-bindings=no`, `terminal=no`, `keep-open=yes`, demuxer cache capped at
    about 64 MiB.
  - An event thread observes `time-pos`, `duration`, `pause`, `paused-for-cache`,
    `track-list`, `eof-reached` and `volume`, and publishes a `StateFlow<PlayerState>`.
    Position updates reach the UI at most 4 times a second.
  - The `SoftwareVideoSurface` uses mpv's render API type `sw`. It runs on its own render
    thread, woken by mpv's update callback, and renders at the composable's pixel size
    (never larger than the video). It double-buffers into Skia bitmaps, and Compose draws the
    latest one. Rendering stops while the surface isn't visible.
- **Player UI.** The controls overlay hides after 3 s without mouse movement. Seek bar, time,
  play/pause, volume, audio and subtitle menus, fullscreen.
  - Keys: Space (play/pause), ←/→ (seek 10 s), ↑/↓ (volume), F (fullscreen), Esc (leave
    fullscreen or close the player).

### Offline mode

A `Connectivity` component probes the server (`/System/Info/Public`) at startup, after any
failed request, and every 30 s while offline. When offline:

- A banner says "Offline — showing downloads".
- Navigation offers Downloads only.
- Browse screens show a clear empty state instead of errors.

### Bundling libmpv

A Gradle task `:desktopApp:prepareMpv` downloads pinned archives, checks their SHA-256, and
stages the libraries for the current OS and architecture into
`desktopApp/mpv-dist/<os>-<arch>/`. That folder is not committed. Compose's
`appResourcesRootDir` points at it, so the libraries ship inside the package, and
`./gradlew :desktopApp:run` finds them too.

- **macOS (arm64, x64):** media-kit `libmpv-darwin-build`
  `libmpv-libs_<v>_macos-<arch>-video-default.tar.gz`, an LGPL-compatible playback build.
  Make sure every install name is relative (`@loader_path`/`@rpath`), then ad-hoc sign.
- **Windows (x64, arm64):** the official mpv release
  `libmpv-<v>-<arch>-w64-mingw32-lgpl.zip` (`libmpv-2.dll`).
- **Linux (x64, arm64):** built by a script in a pinned Debian container. It copies
  `libmpv.so.2` and its dependencies, minus glibc and the system graphics stack, and sets
  `RUNPATH=$ORIGIN`.

At runtime, `MpvLibrary` loads from the `compose.application.resources.dir` system property.
If loading fails, the player shows a clear error; in a correct package that never happens.

**Packages:** `packageDmg` on macOS, `packageMsi` on Windows, `packageDeb` plus a portable
folder on Linux. The Java runtime is a trimmed `jlink` image from a JDK 21+ provisioned by
Gradle toolchains. The Android Studio JBR has no `jpackage`.

**CI:** a GitHub Actions workflow runs the tests and builds the three packages on macOS,
Windows and Ubuntu runners. It is ready for when the repository gets a remote.

### Performance

- **Images:** always requested at display size, with `quality=80`. The Coil memory cache is
  capped (about 64 MB) and the disk cache too (200 MB).
- **Lists:** lazy grids with stable keys, pages of 50, the next page loaded near the end.
- **API:** only the `Fields` a screen needs.
- **Downloads:** streamed with a fixed buffer, throttled progress updates.
- **Player:** rendering at view size, stopped when hidden, hardware decoding, capped demuxer
  cache, throttled position updates.
- **JVM:** `-XX:+UseSerialGC`, `-Xmx512m`, and an AppCDS archive in the private folder for
  faster startup.
- **Checked on this Mac and recorded in `docs/performance.md`:**
  - startup time to Home;
  - memory (RSS) on Home and while playing;
  - CPU while playing 1080p H.264;
  - mpv's dropped-frame count during playback, which must stay at 0 for 1080p30 H.264 in a
    1080p window.

This Mac is not a low-end device. Those figures are a baseline for catching regressions, not
proof of low-end behaviour.

### UI

Dark theme. Desktop layout: a sidebar on the left, content on the right.

```
┌───────────────┬────────────────────────────────────────────────┐
│ Jellyfin Rust │ Continue watching                              │
│               │ [poster] [poster] [poster] [poster]  →         │
│ ⌂ Home        │ Latest in Movies                               │
│ ▤ Movies      │ [poster] [poster] [poster] [poster]  →         │
│ ▤ Shows       │ Latest in Shows                                │
│ ⤓ Downloads 2 │ [poster] [poster] [poster] [poster]  →         │
│ ⎋ Sign out    │                                                │
└───────────────┴────────────────────────────────────────────────┘

Details: backdrop · Title (2021) · 1h 52m
         [▶ Play / Resume 12:31]  [⤓ Download | 45% ❚❚ ✕ | ✓ Downloaded 🗑]
         Overview…
Series:  season tabs → episode rows, each with its own download state;
         "Download season" and "Download series" buttons.
```

## Testing

- **Unit tests** (`commonTest`, `desktopTest`):
  - API requests, headers and parsing, against Ktor `MockEngine`.
  - The download manager against a fake server that honours `Range`: resume, start over on
    `200`, size mismatch, pause, cancel, free-space failure, recovery after restart, series
    expansion without duplicates.
  - Repositories and the DB (in-memory Room), the source resolver, the start-position and
    progress-sync rules.
  - The mpv option builder, event mapping and frame-size computation.
- **UI tests** (Compose `runComposeUiTest`, `desktopTest`), one set per screen with fake
  state: sign-in (validation, errors), home, library grid paging, details (download button in
  each state), Downloads (progress, pause/resume, delete), player controls (overlay show and
  hide, seek, menus), offline banner and navigation.
- **libmpv smoke test** (`desktopTest`): load the staged libmpv, open a generated two-second
  clip, render one frame through the `sw` API, and check that it isn't blank.
- **Manual check of every change:**
  - The desktop app (`./gradlew :desktopApp:run`) against `../rust-impl`, run on port 8150
    with scratch data and media, driven on screen.
  - Offline: stop the server, then check that the app starts offline and plays downloads.
  - Packaging: install the `.dmg` on this Mac, with no VLC or mpv on the `PATH`, and play a
    video.
- **Review loop per feature:** run a code review, fix every finding, and repeat until clean.

## Calls made while writing this (not yet confirmed by the user)

- **App identity:** display name "Jellyfin Rust", package and bundle id
  `dev.jellyfinrust.client`.
- **Rendering:** software render first, on every desktop OS (see Approaches). The native
  child window for Windows and Linux comes later.
- **"Prepare for git actions":** read as both a clean repo ready to push (`main` branch,
  ignore rules) and a GitHub Actions CI workflow.
- **Scope:** search is out of v1. Offline progress sync and external subtitles are in.
- **Closing the window quits the app.** Running downloads resume at the next launch; there is
  no tray icon or background service.
- **Download location is fixed** to the private folder; there is no folder picker.
- **The access token is stored in the database** inside the private folder, not in the OS
  keychain.
- **Plain `http://` server URLs are allowed** (local servers). Android gets a cleartext
  network config to match.

## Left to the builder

- The exact database schema and the DTO fields beyond those named here.
- Visual details within the dark theme and the layout above.
- The order of implementation tasks and the commit granularity, within one commit per change.
- The exact pinned versions and checksums of the libmpv archives.
- Whether a stopped report near the end of an item marks it played on `../rust-impl`. Check
  this in its code; there is no separate "mark played" route.

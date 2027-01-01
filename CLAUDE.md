# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

A Kotlin Multiplatform + Compose Multiplatform client for the Jellyfin-compatible server in
`../rust-impl` (it speaks the Jellyfin API, so upstream Jellyfin should work too). Targets:
Desktop (macOS, Windows, Linux), Android and iOS. **The current goal is the desktop client.**
Android and iOS are tested on a connected device or a simulator (see below).

## Working rules

- **Test every change manually.** Unit and UI tests are not enough. Run the desktop app
  against a real server and check the behaviour on screen. Start the server from
  `../rust-impl` with your own port, data and media folders so you never touch a running
  instance:
  `./start.sh --host 127.0.0.1 --port 8150 --data-dir <scratch>/data --media <scratch>/media`.
- **Every change comes with UI tests and unit tests.** Logic gets unit tests; every screen or
  component you add or change gets Compose UI tests.
- **Review loop for every feature.** When a feature is implemented, review it, fix every
  finding, and review again until a review comes back clean. Only then is the feature done.
  Every review runs in a fresh agent with fresh context (not a fork of the implementer's
  conversation); whoever wrote the code never reviews it.
- **Commit every change.** Make a commit after each small, coherent change, on the exact tree
  that passed the gates below.
- **Check every commit for leaks before it is pushed.** After each commit, and before any
  push, check the commit (`git show <sha>`) for confidential or sensitive information:
  passwords, tokens, API keys, private server addresses, personal data, real user names or
  emails, local paths that identify a person. Run the check in a fresh agent on Sonnet 5.5.
  If it finds anything, amend or rewrite the commit before pushing.
- **Performance matters: the app must run on low-end devices.** Request images at the size
  they are shown, page long lists, never hold a whole download in memory, and keep work off
  the UI thread.
- **Everything is bundled.** Users install nothing: the packaged app ships its own Java
  runtime and libmpv. Never add a runtime dependency on something installed on the system.
- **Downloads stay in the app's private data folder** and nowhere else.

## Commands

```bash
./gradlew :shared:jvmTest                     # unit and Compose UI tests (desktop JVM)
./gradlew :shared:jvmTest --tests '*Login*'   # tests filtered by class name
./gradlew :desktopApp:run                     # run the desktop app
./gradlew :androidApp:assembleDebug           # Android debug APK
xcodebuild -project iosApp/iosApp.xcodeproj -target iosApp -sdk iphonesimulator -arch arm64 \
  -configuration Debug build CODE_SIGNING_ALLOWED=NO SYMROOT=$PWD/iosApp/build   # iOS simulator
```

- Gradle runs on any JDK 17+ (`JAVA_HOME`); the build compiles with a JDK 21 toolchain that
  Gradle downloads itself (foojay).
- Android needs SDK Platform 37.2 (`sdkmanager "platforms;android-37.2"`); `local.properties`
  holds `sdk.dir` and is not committed.
- iOS builds only for Apple Silicon simulators and devices (`iosSimulatorArm64`, `iosArm64`).
  `xcodebuild -scheme … -destination 'generic/platform=iOS Simulator'` doesn't work here, so
  build the target directly as above.
- Android on a device: `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`, then
  `adb reverse tcp:8150 tcp:8150` so the device reaches the dev server at `http://127.0.0.1:8150`.
  Check screens with `adb exec-out screencap -p` and drive them with `adb shell input`.
- iOS simulator: `xcrun simctl boot <udid>` (iOS 18.5 or newer), then `xcrun simctl install booted "iosApp/build/Debug-iphonesimulator/Jellyfin Rust.app"`
  and `xcrun simctl launch booted dev.jellyfinrust.client`. It reaches the dev server on `127.0.0.1` directly.
  Compose test tags are accessibility identifiers, so an XCUITest can drive the app.
- iOS on a device: run the command above from the repo root with `-sdk iphoneos` and `TEAM_ID=<your team>` instead of
  `CODE_SIGNING_ALLOWED=NO` (never commit the team ID; it is appended to the bundle ID), then
  `xcrun devicectl device install app --device <name> "iosApp/build/Debug-iphoneos/Jellyfin Rust.app"` and
  `xcrun devicectl device process launch --console --terminate-existing --device <name> <bundle id>`.
  `xcrun devicectl device capture screenshot --device <name> --destination <file>.png` takes screenshots. The device can't use the Mac's `127.0.0.1`: bind the
  dev server to the Mac's LAN address.
- iOS playback uses libmpv like desktop (`shared/src/iosMain/.../player/mpv`), drawn with OpenGL ES. `:shared:prepareIosMpv`
  stages the pinned frameworks in `iosApp/mpv-dist/` (git-ignored; the iOS builds run it), and the Xcode phase "Embed libmpv"
  copies and signs them. `./gradlew :shared:iosSimulatorArm64Test` plays a clip through it. The simulator's libmpv has no
  sound and no hardware decoding: check both on a device.
- Swipes up and down on the player's picture (`LevelSwipes`, touch only) change the brightness (left half) and the volume (right half), with
  the level shown on that side and the controls hidden meanwhile (a finger shows hidden controls only once it is no such swipe), through
  `PlatformServices.swipeLevels`: the window's brightness and the device's media volume on Android; on iOS the screen's
  brightness, given back while the app is not active, and the player's own volume. The simulator's screen shows no brightness: check it on a device.
- The player's lock (`PlayerLock.kt`, `PlayerUi.locked`) covers the picture with a layer that takes every touch and
  Android's Back, and keeps the player's keys from it. A tap or key shows the unlock button for 3 s, a tap on it (or Enter)
  unlocks. The button is always there for screen readers: check with `adb shell uiautomator dump`. An error screen is not
  locked, nor is the question at the end of an episode (the lock goes on with the next one). The system's media controls and the volume buttons still work.
- The app's own settings are in `settings/SettingsStore.kt` (`AppGraph.settings`): one property each, observed as a `StateFlow` and saved
  in the key-value table. `ui/settings` lists them, a row each (`SettingRow`) that opens the setting's own screen (`Route.SettingDetails`); their names are in the bar above (`settingsTitle`). The experimental ones share a row and a screen of switches. The setting for the end of an episode goes into `afterEnd`. With "Ask" the
  player stops, and `NextEpisodeQuestion` takes the place of the whole player screen: the picture's view is what keeps the device's
  screen on (Android for as long as it is shown, iOS while it plays), so the screen can turn off until the next episode plays. In the
  background nothing starts: the media controls go once the stop report is sent, and the question is there when the app is opened again (unless the system ended the app meanwhile). A sleep timer that runs out during the question ends the app as it does during playback. Noticed more than `SleepTimer.CHECK_MS` late (the device slept or the app was suspended), during the question or a pause, it only leaves the player if the app is on screen (`PlatformServices.onScreen`) or comes there within 3 s, so the app doesn't quit in front of the user who opens it again; not on screen it ends the app as usual. One that is overdue and not noticed yet is dropped when the user plays on (after a pause or the question).
- A playback moves between devices with Jellyfin's own calls (`playback/PlaybackTransfer.kt`): the home screen offers what the
  user's other sessions play. While the screen can be seen, and not offline, it holds a WebSocket of its own (`PlaybackTransfer.changes`): its first message is `SessionsStart`, which
  tells the server that no player is behind it, and the server answers with a `Sessions` message (what `GET /Sessions` lists) at once and after every change. Commands that arrive there are ignored. When nothing comes for 3 s (an older server, a lost connection)
  `HomeModel` asks `GET /Sessions` every 10 s until it does, and the connection is tried again after 2 to 30 s. The card changes only with what it shows; the position comes from `HomeModel.latest`. And "Continue here" sends that
  session `Pause`, starts from the position and tracks it reports then, and sends it `Stop`. The user waits for that answer on the loading screen, so
  a session without a connection (`SupportsRemoteControl` and `SupportsMediaControl` in the session list) isn't asked: its last report counts at once, as it stands (at most a report's interval back), and it
  gets only the `Stop`, which the server keeps for it. A connected device that doesn't answer in 2 s is gone: its last report counts too. The player that gives a playback away hears of it on the server's WebSocket (`playback/ServerCommands.kt`),
  open only while it plays and for up to 15 minutes of a pause. A stop also ends the sleep timer, and works while the player is locked or asks for the next episode. The taker's `Stop`
  has `takenOver=true`, and the server's message then names the taker (`TakenOverBy`): `AppGraph.takenOver` keeps that, outside the player, which is left, and `TakenOverDialog` shows it over the screen behind until it is read, something else is played or the user signs out. A server without these calls offers nothing, or only the last report.
- Playback goes on in the background on Android and iOS (the sound; always on, there is no setting). `PlayerModel` needs no
  screen for its reports, the sleep timer, the next episode and leaving the player when nothing follows. What happens at the
  end of a playback is one pure function, `afterEnd` (`ui/player/AfterEnd.kt`): play the next episode, ask whether it plays, wait for its lookup (made
  once more if it failed), or leave. mpv (desktop, iOS) reports a lost connection as an end: a stream that ended well
  before its length stays open, unless the next episode is known already and plays by itself. Leaving ends the sleep timer too, as closing the player does. The model leaves the player itself (`leave`), so it is closed also when the end came in
  the background. The stop report is made before the screen behind shows, which waits for it (`awaitPlaybackReports`) before it
  reads the watched state, and the player is released once the report is sent. `PlayerModel` shows its state in the system's media controls through
  `MediaControls` (`playback/MediaControls.kt`) and takes their commands (`RemoteCommand`) as the screen's own buttons.
  A failure (the next episode, a restarted stream, a playback error) takes the media controls away, with the error
  left on the player screen; they come back when something is started there again, or the player plays on by itself. A playback error sends the stop report
  then, not when the player is closed. Whenever playback ends where the app may be in the background (its end with nothing to
  follow or with the question, a failure, the sleep timer, the system's stop, a stop from another device), the controls stay, paused and deaf, until the stop report is sent (`afterStop`, a few seconds
  at most; at once when none is on its way): on Android they are what keeps the app alive and on the network. Closing the
  player on screen takes them away at once, except those that already wait for a stop report: they stay until it is sent.
  - Android: `player/session` holds `PlaybackService` (a Media3 `MediaSessionService`, foreground type `mediaPlayback`)
    and `SessionPlayer`, a stand-in player for the session that mirrors the model. ExoPlayer has its video track off while
    no activity is started (`AppVisibility`, made in `Application.onCreate`; an activity made again for a configuration
    change doesn't count as stopped). The session outlives the service: the service
    enters the foreground when the player opens and leaves it ten minutes into a pause,
    and Android may end it after that. It then lets go of the session, and another one is started when the session plays
    again (`playbackServiceStart`). At the end of the last item it stops with the session, once the stop report is sent. Any start of the service may be a foreground service's (the play button of a paused
    notification is one), which Android crashes the app for if no notification follows: so a service that is not in the
    foreground 2.5 s after a start that found it out of the foreground, or stops owing one, enters and leaves the foreground
    with an empty notification, and one that finds no session (the app died) also cancels the notification left behind.
    (Media3 starts the service again for every update of its notification while it is in the foreground: those starts owe
    nothing.) The service stops with `stopSelfResult`, so not while a start is still on its way to it: that start gets the
    empty notification when it arrives, and then the service stops (so it can outlive its end by more than a moment; a
    playback that began meanwhile then starts another). These decisions are pure functions in `playback/MediaControls.kt`. When the app is swiped from the recent
    apps, the service and session stay until the stop report is sent (at most a few seconds). Check with `adb shell dumpsys media_session`, `dumpsys activity services dev.jellyfinrust.client`
    and `dumpsys notification`; send media keys with `adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE` while the screen is
    on. Not with `cmd media_session dispatch`: on Android 11 its empty caller package crashes Media3's session.
  - iOS: the `audio` background mode. `IosMpvPlayer.setInBackground` turns mpv's video track off there (no GPU work and no
    VideoToolbox in the background), and `IosMediaControls` publishes Now Playing and handles the remote commands. A player
    released in the background stops its sound at once and frees its GPU objects and the mpv handle only when the app is
    back on screen (`IosMpvPlayer.release`). `IosAppState` is the one listener to iOS's background notifications and tells
    the players (`observe`); don't add a second observer that reads its state. The simulator has no sound and no lock screen: check this on a device.
- Skipping the intro, the credits and so on: once an item is opened, `PlayerModel` asks `GET /MediaSegments/{id}` with the id of the media source that plays (`mediaSegments`, `playback/MediaSegments.kt`). Playback
  never waits for the answer, and any failure means there are none. At every position `skippableAt` (`ui/player/SkipSegments.kt`, a pure function beside `afterEnd`) says what can be skipped, and only a change of
  the button (`PlayerUi.skip`, `SkipButton`) reaches the screen. A skip goes through `seekInFile`, whose target counts as the position until the player is there. Skipping what reaches the end of the file (up to 5 s before it) doesn't
  seek: the whole length is reported and `goOnAfterEnd` decides, as at the real end; the player is paused and what it says is ignored meanwhile (`skippedToEnd`). On iOS
  `VideoPlayer.pauseAtEnd` also asks for background time, as a real end does, for the next episode may still be looked up. The controls stay as they were while the player buffers or a transcode restarts for a skip (`skipping`), for 10 s at most. The button's place is always there as a live region,
  its touches don't show the controls (`SkipTouches`), and the subtitles rise above it. A locked player shows none.
  Each kind has its setting (`SettingsStore.segmentAction`), asked at every position. What is skipped automatically is the model's work, so it goes on in the background and while locked, but only while it plays; each segment goes once, and not when the user
  seeks back into it (`PlayerModel.skipped`): it has the button then. For 6 s the screen says "Intro skipped" with "Undo" (`SkipPrompt.done`); `S` does what the button on screen does, and nothing without one.
  A download keeps its segments in its row (`StoredItem.segments`), fetched with it or ahead of its turn. They count at once when it is played (`ResolvedPlayback.savedSegments`), and `DownloadManager.refreshSegments` asks the server meanwhile and saves what it says now, which is how older downloads get theirs. To test it, make a file with chapters named "Intro" and "Credits" (`ffmpeg` with an FFMETADATA file): the dev server finds them in its scan.
- Downloads go on in the background on Android and iOS. `DownloadManager` is the queue on every platform; `FileTransfer` fetches one
  file, and `DownloadBackground` is what the platform does around it (`PlatformServices.fileTransfer`, `downloadBackground`; neither
  does anything special on desktop). `DownloadManager.status` is what a notification shows, from the press of a download button on.
  - Android: the app itself transfers (`DownloadTransfer`), and `BackgroundKeeper` (common and tested; `DownloadKeeper` puts Android behind it)
    has Android keep it running: a user-initiated data transfer job on Android 14 and later, before that a `dataSync` foreground service with a job every ten
    minutes that starts the app again if it was ended. The user-initiated job can only be scheduled while the app is on screen, so it
    is at the press of the button. When Android stops the job (no network, say) with the app away, the queue is held
    (`DownloadManager.hold`) and goes on from the part file when the job runs again. A server that doesn't answer for two minutes in the
    background ends the job too, to be tried again after 1, 2, 3 minutes and so on (before Android 14 after 10, 20, 30 minutes and so on, at most 3 hours, and after 10 again once something has arrived or the app was opened; the count is in the shared preferences `downloads`). After a restart of the phone downloads go on when the app is opened. Check with `adb shell dumpsys jobscheduler dev.jellyfinrust.client`; stop the job as
    Android would with `adb shell cmd jobscheduler timeout dev.jellyfinrust.client 1`; end the app with
    `adb shell run-as dev.jellyfinrust.client kill -9 <pid>` (`am kill` leaves an app alone that has a job running).
  - iOS: `UrlSessionDownloads` hands files to a background `URLSession`, which goes on while the app is suspended or gone;
    `SystemFileTransfer` (common, tested with a fake) keeps what came of it beside the part file until the queue asks for it. Up to ten queued
    files are handed over ahead of their turn, as iOS delays what an app starts from the background. iOS starts the app when all it was handed is
    done (`handleDownloadEvents`, called by `iOSApp.swift`), maybe without a screen: so with the app away, the notifications of a queue come together at
    its end. iOS retries a lost connection by itself, during which the download stands still without "Waiting for the server". To go on after an interruption it needs a server that sends an `ETag`
    or `Last-Modified`; without, the file starts over, as it does after a new sign-in. Check on a device: the simulator doesn't suspend apps as a phone does.

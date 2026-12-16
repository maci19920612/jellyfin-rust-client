# iOS playback plan

**Goal:** play movies and episodes on iOS with the bundled libmpv.
**Spec:** `docs/superpowers/specs/2026-12-16-ios-playback-design.md`. Executed inline, on `main`.

**Architecture.** `MpvOptions`, `MpvConstants` and `MpvStateReducer` move from `jvmMain` to
`commonMain` (same package). `iosMain` gets a player over a cinterop of `client.h`/`render_gl.h`
and a `UIView` with a `CAEAGLLayer` that mpv draws into. `Shared` stays a static framework: Xcode
links `Mpv` and a build phase embeds and signs the 18 dynamic frameworks.

## Tasks
1. **Staging and linking.** `iosApp/mpv/prepare-ios-mpv.sh` downloads the pinned xcframeworks
   (SHA-256 `28b528c8…`), removes build-machine rpaths and writes `iosApp/mpv-dist/<sdk>/*.framework`
   (git-ignored). Gradle task `:shared:prepareIosMpv` runs it before the cinterop. Xcode: search path,
   `-framework Mpv`, embed-and-sign phase.
2. **Shared mpv code.** Move the three files; `mpvOptions(hwdec: String = "auto-copy-safe")`.
   Test: the given `hwdec` replaces only that option.
3. **`IosMpvPlayer`** (`VideoPlayer`) with `MpvGlRenderer`. Tests on the simulator (`iosTest`): plays a
   clip to its end, seeks, starts at a position, lists tracks, reports a missing file, releases.
4. **`IosPlatformServices`:** `createVideoPlayer`, `deviceCapabilities = Permissive`, `VideoSurface`,
   `windowController`; SwiftUI hides the status bar while fullscreen.
5. **iPhone behaviour:** audio session, interruptions, route changes, background, idle timer.
6. **Real device check**, then one fresh-agent review and one fix pass. Docs: `CLAUDE.md`, `README.md`.

## Review focus
- Leaving the app and coming back: the picture must return (VideoToolbox loses its session).
- Closing the player while a slow server is still answering: no hang, no crash.
- Rotation while paused: the frame is redrawn at the new size.
- A call or unplugged headphones: playback pauses and stays paused.
- Switching episode: the last frame and tracks of the old one don't linger.

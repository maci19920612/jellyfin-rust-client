# iOS playback design

Status: approved 2026-12-16.

**Intent.** Play movies and episodes on iPhone and iPad, streamed and downloaded, in the player
screen desktop and Android already share. Downloads are the original files, often MKV, so they
must play offline too.

**Approaches**
1. **libmpv, bundled (chosen).** Plays MKV and nearly every codec, draws its own subtitles, and
   is the player desktop uses. Costs app size, AirPlay video and picture in picture.
2. AVPlayer. Best battery, AirPlay and PiP, but can't open MKV: the server would convert streams
   and MKV downloads wouldn't play offline.

**Design**
- *Bundling:* media-kit `libmpv-darwin-build` v0.7.3 `video-default` (LGPL) for device and arm64
  simulator, pinned by SHA-256, staged by a script, embedded as dynamic frameworks.
- *Player:* a `VideoPlayer` over libmpv's C API. Options and state handling are shared with desktop.
- *Picture:* mpv's OpenGL render API with VideoToolbox decoding; software fallback on the simulator
  if needed.
- *Controls:* the shared player screen. Fullscreen hides the status bar.
- *iPhone behaviour:* sound in silent mode; the screen stays on while playing; playback pauses for
  calls and unplugged headphones. (At first it also paused when the app was left. Since the
  background playback feature the sound plays on there, with the video track off and Now Playing
  controls on the lock screen: see CLAUDE.md.)

**Non-goals:** AirPlay video, picture in picture, HDR output (HDR is tone mapped).

**Stop condition:** if libmpv doesn't run well on a real iPhone, stop and ask before changing player.

# Dev scripts

Manual testing runs against the server in `../rust-impl`, on its own port and scratch folders.

```bash
scripts/dev-server.sh [scratch]        # build and start the server on 127.0.0.1:8150
scripts/seed-server.sh [scratch]       # wizard (admin/admin) + Movies and Shows libraries
scripts/dev-server.sh stop [scratch]   # stop it
```

The scratch folder defaults to `$TMPDIR/jfr-dev`. On the first start, `make-test-media.sh`
fills `<scratch>/media` with:

| File | What it is for |
| --- | --- |
| `Movies/Test Movie (2020)/Test Movie (2020).mkv` | 60 s 720p H.264 + AAC, embedded English SRT, sidecar `.en.srt` |
| `Movies/Perf Clip (2021)/Perf Clip (2021).mp4` | 60 s 1080p30 H.264, for playback performance |
| `Shows/Test Show/Season 01/S01E01, S01E02`, `Season 02/S02E01` | 20 s 360p episodes, for series and season downloads |

Online metadata providers are off in both libraries, so titles stay as named above.

To start the app signed in (automation cannot type passwords), close it and run
`scripts/dev-session.sh <app-data-dir>`, then `./gradlew :desktopApp:run -Pjfr.dataDir=<app-data-dir>`.

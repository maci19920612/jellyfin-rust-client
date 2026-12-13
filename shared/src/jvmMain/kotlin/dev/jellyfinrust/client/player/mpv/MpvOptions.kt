package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.PlaybackSource
import kotlin.math.abs

/**
 * Options set before `mpv_initialize`: render through the software API, decode in hardware where
 * it's safe, ignore user config and mpv's own UI and key bindings, keep the file open at its end,
 * and cap the demuxer cache.
 */
fun mpvOptions(): List<Pair<String, String>> = listOf(
    "vo" to "libmpv",
    "hwdec" to "auto-copy-safe",
    "config" to "no",
    "osc" to "no",
    "input-default-bindings" to "no",
    "input-vo-keyboard" to "no",
    "terminal" to "no",
    "keep-open" to "yes",
    "idle" to "yes",
    "demuxer-max-bytes" to "64MiB",
    "demuxer-max-back-bytes" to "16MiB",
)

/**
 * Properties set right before `loadfile`, instead of `loadfile`'s per-file options argument, whose
 * position differs between the bundled mpv versions (0.36 on macOS, 0.38 and later elsewhere).
 * Header values are joined into mpv's string list with their commas escaped.
 */
fun fileOptions(source: PlaybackSource, startMs: Long): List<Pair<String, String>> {
    val headers = (source as? PlaybackSource.Remote)?.headers.orEmpty()
        .map { (name, value) -> "$name: $value".replace(",", "\\,") }
    return listOf(
        "start" to if (startMs > 0) mpvSeconds(startMs) else "none",
        "http-header-fields" to headers.joinToString(","),
    )
}

/** Milliseconds as mpv's seconds argument, always with a `.` whatever the JVM's locale. */
fun mpvSeconds(ms: Long): String {
    val sign = if (ms < 0) "-" else ""
    val a = abs(ms)
    return "$sign${a / 1000}.${(a % 1000).toString().padStart(3, '0')}"
}

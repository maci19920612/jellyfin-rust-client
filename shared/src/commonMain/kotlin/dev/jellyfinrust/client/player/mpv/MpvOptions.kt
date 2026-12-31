package dev.jellyfinrust.client.player.mpv

import kotlin.math.abs
import kotlin.math.floor

/**
 * Options set before `mpv_initialize`: render through the render API, decode in hardware as [hwdec]
 * says (by default copied back to memory, for the desktop's software renderer), ignore user config, run no scripts (built-in ones included: `config=no` doesn't stop
 * them, and the youtube-dl hook would run a yt-dlp from the user's PATH with the URL and its token),
 * leave out mpv's own UI and key bindings, keep the file open at its end, and cap the demuxer cache.
 * Builds without Lua don't know `osc` and `ytdl`; mpv logs that and carries on.
 *
 * [aheadMiB] is the most mpv loads ahead: what it plays from while the network is interrupted. The default (mpv's own) holds about
 * 25 s of a film of 50 Mbit/s, or 15 s at 80 Mbit/s.
 */
fun mpvOptions(hwdec: String = "auto-copy-safe", aheadMiB: Int = 150): List<Pair<String, String>> = listOf(
    "vo" to "libmpv",
    "hwdec" to hwdec,
    "config" to "no",
    "load-scripts" to "no",
    "osc" to "no",
    "ytdl" to "no",
    "input-default-bindings" to "no",
    "input-vo-keyboard" to "no",
    "terminal" to "no",
    "keep-open" to "yes",
    "idle" to "yes",
    "demuxer-max-bytes" to "${aheadMiB}MiB",
    "demuxer-max-back-bytes" to "16MiB",
)

/**
 * Properties set right before `loadfile`, instead of `loadfile`'s per-file options argument, whose
 * position differs between the bundled mpv versions (0.34 on Linux, 0.36 on macOS, 0.42 on Windows).
 * No `http-header-fields`: mpv would send them on every request, to redirect targets too, so the
 * token travels in the URL instead.
 */
fun fileOptions(startMs: Long): List<Pair<String, String>> = listOf(
    "start" to if (startMs > 0) mpvSeconds(startMs) else "none",
    // mpv keeps a track chosen by number for the next file: each file picks its own again.
    "aid" to "auto",
    // Subtitles start off, as in the web; the player model turns on the one the preferences ask for.
    "sid" to "no",
)

/**
 * mpv's `sub-pos` for subtitles raised by [lift], a part (0..1) of the picture's height. It moves what every mpv version we bundle takes
 * for a subtitle: text (ASS too) aligned to the bottom, which then ends at least [lift] above the picture's bottom and never leaves its top, and
 * images that start in the lower half. Positioned ASS text, and what is at the top or in the middle, stays. Whole numbers, as the older
 * versions take no others.
 */
fun mpvSubtitlePosition(lift: Float): String = floor(100 * (1 - lift.coerceIn(0f, 1f))).toInt().toString()

/** [text] with the value of every `ApiKey` or `api_key` URL parameter hidden, for logs. */
fun withoutTokens(text: String): String = TOKEN_PARAMETER.replace(text) { "${it.groupValues[1]}<hidden>" }

private val TOKEN_PARAMETER = Regex("""(?i)\b(api_?key=)[^&\s"')]+""")

/** Milliseconds as mpv's seconds argument, always with a `.` whatever the JVM's locale. */
fun mpvSeconds(ms: Long): String {
    val sign = if (ms < 0) "-" else ""
    val a = abs(ms)
    return "$sign${a / 1000}.${(a % 1000).toString().padStart(3, '0')}"
}

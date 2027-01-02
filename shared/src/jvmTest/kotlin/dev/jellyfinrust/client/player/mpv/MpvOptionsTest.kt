package dev.jellyfinrust.client.player.mpv

import kotlin.test.Test
import kotlin.test.assertEquals

class MpvOptionsTest {
    @Test
    fun exactOptionList() {
        assertEquals(
            listOf(
                "vo" to "libmpv",
                "hwdec" to "auto-copy-safe",
                "config" to "no",
                "load-scripts" to "no",
                "osc" to "no",
                "ytdl" to "no",
                "input-default-bindings" to "no",
                "input-vo-keyboard" to "no",
                "terminal" to "no",
                "keep-open" to "yes",
                "idle" to "yes",
                "demuxer-max-bytes" to "150MiB",
                "demuxer-max-back-bytes" to "16MiB",
            ),
            mpvOptions(),
        )
    }

    @Test
    fun aPlatformChoosesItsHardwareDecodingAndCacheAndNothingElseChanges() {
        val chosen = setOf("hwdec", "demuxer-max-bytes")
        val ios = mpvOptions(hwdec = "videotoolbox", aheadMiB = 64)
        assertEquals(mapOf("hwdec" to "videotoolbox", "demuxer-max-bytes" to "64MiB"), ios.toMap().filterKeys { it in chosen })
        assertEquals(mpvOptions().filter { it.first !in chosen }, ios.filter { it.first !in chosen })
    }

    @Test
    fun mpvRunsNoScriptsAndNoYoutubeDl() {
        // Lua builds (Windows, Linux) would otherwise run a yt-dlp found on PATH with a URL that
        // failed to open, its ApiKey included, as a command-line argument anyone can read in ps.
        val options = mpvOptions().toMap()
        assertEquals("no", options["ytdl"])
        assertEquals("no", options["load-scripts"])
    }

    @Test
    fun mpvIsGivenNoHeaders() {
        // The token travels in the URL's ApiKey; a header would go to every redirect target too.
        assertEquals("12.500", fileOptions(startMs = 12_500).toMap()["start"])
        assertEquals("none", fileOptions(startMs = 0).toMap()["start"])
        assertEquals(setOf("start", "aid", "sid"), fileOptions(startMs = 0).map { it.first }.toSet())
    }

    @Test
    fun everyFileStartsWithTheAutomaticAudioAndSubtitleChoice() {
        // A track picked by number on one file must not carry over to the next.
        assertEquals("auto", fileOptions(0).toMap()["aid"])
        // The web opens with subtitles off; the player model turns on the one the preferences ask for.
        assertEquals("no", fileOptions(0).toMap()["sid"])
    }

    @Test
    fun raisedSubtitlesAreAWholePercentageNeverTooLow() {
        assertEquals("100", mpvSubtitlePosition(0f))
        assertEquals("75", mpvSubtitlePosition(0.25f))
        assertEquals("74", mpvSubtitlePosition(0.251f)) // rounded up the picture
        assertEquals("0", mpvSubtitlePosition(1f))
        assertEquals("0", mpvSubtitlePosition(3f))
    }

    @Test
    fun logsNeverShowTheToken() {
        assertEquals(
            "Opening failed: http://h/Videos/1/stream?static=true&ApiKey=<hidden>&x=1 (api_key=<hidden>)",
            withoutTokens("Opening failed: http://h/Videos/1/stream?static=true&ApiKey=s3cr%2Ft&x=1 (api_key=abc)"),
        )
        assertEquals("http://h/Subtitles/3/Stream.srt?apikey=<hidden>", withoutTokens("http://h/Subtitles/3/Stream.srt?apikey=tok"))
    }

    @Test
    fun startIsInSecondsWithAPoint() {
        assertEquals("3723.004", fileOptions(3_723_004).toMap()["start"])
        assertEquals("0.001", fileOptions(1).toMap()["start"])
    }

    @Test
    fun secondsArgumentsUseAPointWhateverTheLocale() {
        assertEquals("-10.000", mpvSeconds(-10_000))
        assertEquals("90.250", mpvSeconds(90_250))
    }
}

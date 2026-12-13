package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.PlaybackSource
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
                "osc" to "no",
                "input-default-bindings" to "no",
                "input-vo-keyboard" to "no",
                "terminal" to "no",
                "keep-open" to "yes",
                "idle" to "yes",
                "demuxer-max-bytes" to "64MiB",
                "demuxer-max-back-bytes" to "16MiB",
            ),
            mpvOptions(),
        )
    }

    @Test
    fun remoteFileOptionsCarryTheHeaderWithEscapedCommas() {
        val source = PlaybackSource.Remote(
            "http://h/Videos/1/stream?static=true",
            mapOf("Authorization" to """MediaBrowser Client="Jellyfin Rust", Device="Mac", Token="t""""),
        )
        assertEquals(
            listOf(
                "start" to "12.500",
                "http-header-fields" to """Authorization: MediaBrowser Client="Jellyfin Rust"\, Device="Mac"\, Token="t"""",
            ),
            fileOptions(source, startMs = 12_500),
        )
    }

    @Test
    fun severalHeadersAreSeparateListItems() {
        val source = PlaybackSource.Remote("http://h/x", linkedMapOf("A" to "1", "B" to "2,3"))
        assertEquals("A: 1,B: 2\\,3", fileOptions(source, 0).toMap()["http-header-fields"])
    }

    @Test
    fun localFilesClearHeadersAndStartAtTheBeginning() {
        assertEquals(
            listOf("start" to "none", "http-header-fields" to ""),
            fileOptions(PlaybackSource.Local("/data/downloads/1/media.mkv"), startMs = 0),
        )
    }

    @Test
    fun startIsInSecondsWithAPoint() {
        assertEquals("3723.004", fileOptions(PlaybackSource.Local("/x"), 3_723_004).toMap()["start"])
        assertEquals("0.001", fileOptions(PlaybackSource.Local("/x"), 1).toMap()["start"])
    }

    @Test
    fun secondsArgumentsUseAPointWhateverTheLocale() {
        assertEquals("-10.000", mpvSeconds(-10_000))
        assertEquals("90.250", mpvSeconds(90_250))
    }
}

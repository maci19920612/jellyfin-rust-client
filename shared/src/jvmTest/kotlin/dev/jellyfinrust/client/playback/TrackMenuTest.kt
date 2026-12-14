package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.MediaStream
import kotlin.test.Test
import kotlin.test.assertEquals

/** The server's streams of a multi-track mkv, as ../rust-impl lists them. */
private val multiTrack = listOf(
    MediaStream(0, "Video", codec = "h264", displayTitle = "H264"),
    MediaStream(1, "Audio", codec = "ac3", language = "eng", title = "Surround", displayTitle = "Surround", channels = 6),
    MediaStream(2, "Audio", codec = "aac", language = "hun", displayTitle = "AAC (hun)", channels = 2, isDefault = true),
    MediaStream(3, "Audio", codec = "eac3", language = "ger", title = "Commentary", displayTitle = "Commentary", channels = 6),
    MediaStream(4, "Audio", codec = "aac", displayTitle = "AAC", channels = 1),
    MediaStream(5, "Subtitle", codec = "subrip", language = "eng", title = "English", displayTitle = "English"),
    MediaStream(6, "Subtitle", codec = "subrip", language = "hun", displayTitle = "SUBRIP (hun)"),
    MediaStream(7, "Subtitle", codec = "subrip", language = "hun", title = "Forced", displayTitle = "Forced", isForced = true),
    MediaStream(8, "Subtitle", codec = "subrip", language = "ger", title = "SDH", displayTitle = "SDH"),
    MediaStream(9, "Subtitle", codec = "srt", language = "hun", title = "HUN (srt)", displayTitle = "HUN (srt)", isExternal = true),
)

class TrackMenuTest {
    @Test
    fun audioLabelsAreTheWebsLabels() {
        assertEquals(
            listOf(
                "English - Surround - Dolby Digital - 5.1",
                "Hungarian - AAC - Stereo - Default",
                "German - Commentary - Dolby Digital+ - 5.1",
                "AAC - Mono",
            ),
            multiTrack.filter { it.type == "Audio" }.map(::streamLabel),
        )
    }

    @Test
    fun subtitleLabelsAreTheWebsLabels() {
        assertEquals(
            listOf(
                "English - SUBRIP", // the title repeats the language: said once
                "Hungarian - SUBRIP",
                "Forced - Hungarian - SUBRIP", // the title repeats "Forced": said once
                "German - SDH - SUBRIP",
                "Hungarian - HUN (srt) - SUBRIP", // an external srt is SUBRIP too
            ),
            multiTrack.filter { it.type == "Subtitle" }.map(::streamLabel),
        )
    }

    @Test
    fun labelEdgeCases() {
        // Unknown language codes are shown upper-cased, other codecs upper-cased, odd channel counts as "Nch".
        assertEquals("XYZ - FLAC - 3ch", streamLabel(MediaStream(1, "Audio", codec = "flac", language = "xyz", channels = 3)))
        assertEquals("Japanese - DTS - 7.1", streamLabel(MediaStream(1, "Audio", codec = "dts", language = "jpn", channels = 8)))
        assertEquals("English - Default", streamLabel(MediaStream(1, "Audio", language = "en", isDefault = true)))
        // Nothing to build from: the server's DisplayTitle, then the index.
        assertEquals("Mystery", streamLabel(MediaStream(4, "Subtitle", displayTitle = "Mystery")))
        assertEquals("Track 4", streamLabel(MediaStream(4, "Subtitle")))
        // Blank fields count as missing.
        assertEquals("Track 4", streamLabel(MediaStream(4, "Subtitle", language = " ", title = "", codec = " ")))
    }

    private fun audioTracks(selected: Int) = (1..4).map {
        Track(it, null, null, null, selected = it == selected, external = false)
    }

    private fun subtitleTracks(selected: Int?) = (1..4).map { Track(it, null, null, null, it == selected, external = false) } +
        Track(5, "HUN (srt)", "hun", "subrip", selected == 5, external = true)

    @Test
    fun menuIsTheServersTracksInTheServersOrderWithThePlayersIds() {
        val audio = audioMenu(multiTrack, audioTracks(selected = 2))
        assertEquals(listOf(1, 2, 3, 4), audio.map { it.id })
        assertEquals(listOf(false, true, false, false), audio.map { it.selected })
        assertEquals("Hungarian - AAC - Stereo - Default", audio[1].label)

        val subs = subtitleMenu(multiTrack, subtitleTracks(selected = 5))
        assertEquals(listOf(1, 2, 3, 4, 5), subs.map { it.id })
        assertEquals(listOf(false, false, false, false, true), subs.map { it.selected })
        assertEquals("Hungarian - HUN (srt) - SUBRIP", subs.last().label)
    }

    @Test
    fun nothingSelectedWhenTheSubtitlesAreOff() {
        assertEquals(List(5) { false }, subtitleMenu(multiTrack, subtitleTracks(selected = null)).map { it.selected })
    }

    @Test
    fun anUnplayableTrackIsMatchedByLanguageAndLeftOut() {
        // The player dropped the first audio track (an unsupported codec): its ids start at the second.
        val player = listOf(
            Track(7, null, "hun", "aac", selected = true, external = false),
            Track(8, "Commentary", "ger", "eac3", selected = false, external = false),
            Track(9, null, null, "aac", selected = false, external = false),
        )
        val audio = audioMenu(multiTrack, player)
        assertEquals(listOf(7, 8, 9), audio.map { it.id })
        assertEquals(
            listOf("Hungarian - AAC - Stereo - Default", "German - Commentary - Dolby Digital+ - 5.1", "AAC - Mono"),
            audio.map { it.label },
        )
        assertEquals(listOf(true, false, false), audio.map { it.selected })
    }

    @Test
    fun twoTracksOfOneLanguageAreToldApartByTitle() {
        val streams = listOf(
            MediaStream(1, "Subtitle", codec = "subrip", language = "eng", title = "Full"),
            MediaStream(2, "Subtitle", codec = "hdmv_pgs_subtitle", language = "eng", title = "Signs"),
            MediaStream(3, "Subtitle", codec = "subrip", language = "eng", title = "SDH"),
        )
        // The player can't show the bitmap track.
        val player = listOf(
            Track(1, "Full", "eng", "subrip", false, external = false),
            Track(2, "SDH", "eng", "subrip", true, external = false),
        )
        val menu = subtitleMenu(streams, player)
        assertEquals(listOf(1, 2), menu.map { it.id })
        assertEquals(listOf("English - Full - SUBRIP", "English - SDH - SUBRIP"), menu.map { it.label })
    }

    @Test
    fun externalTracksAreMatchedAmongExternalOnes() {
        val streams = listOf(
            MediaStream(1, "Subtitle", codec = "subrip", language = "eng", title = "Embedded"),
            MediaStream(2, "Subtitle", codec = "srt", language = "eng", title = "ENG (srt)", isExternal = true),
        )
        // The player lists the file it was given first.
        val player = listOf(
            Track(1, "ENG (srt)", "eng", "subrip", true, external = true),
            Track(2, "Embedded", "eng", "subrip", false, external = false),
        )
        val menu = subtitleMenu(streams, player)
        assertEquals(listOf(2, 1), menu.map { it.id })
        assertEquals(listOf(false, true), menu.map { it.selected })
    }

    @Test
    fun withoutServerStreamsThePlayersOwnTracksAreListed() {
        val player = listOf(
            Track(1, "English (embedded)", "eng", "subrip", false, external = false),
            Track(2, null, "hun", "subrip", true, external = true),
            Track(3, null, null, null, false, external = false),
        )
        val menu = subtitleMenu(emptyList(), player)
        assertEquals(listOf(1, 2, 3), menu.map { it.id })
        assertEquals(listOf("English (embedded)", "hun", "Track 3"), menu.map { it.label })
        assertEquals(listOf(false, true, false), menu.map { it.selected })
    }

    @Test
    fun noStreamOfTheKindMeansPlayersTracksToo() {
        // The server lists no subtitles, but the player found one anyway.
        val player = listOf(Track(1, "Found", "eng", "subrip", false, external = false))
        assertEquals(listOf("Found"), subtitleMenu(multiTrack.filter { it.type != "Subtitle" }, player).map { it.label })
    }
}

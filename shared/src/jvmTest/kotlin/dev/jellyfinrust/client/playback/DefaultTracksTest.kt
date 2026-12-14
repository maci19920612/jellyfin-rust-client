package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.MediaStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The web's choice of tracks to start with (jf-web `api.rs` `select_default_subtitle`, `player.rs` `default_audio_idx`). */
class DefaultTracksTest {
    private val streams = listOf(
        MediaStream(0, "Video", codec = "h264"),
        MediaStream(1, "Audio", codec = "ac3", language = "eng"),
        MediaStream(2, "Audio", codec = "aac", language = "hun", isDefault = true),
        MediaStream(3, "Subtitle", codec = "subrip", language = "eng"),
        MediaStream(4, "Subtitle", codec = "subrip", language = "hun", isForced = true),
        MediaStream(5, "Subtitle", codec = "subrip", language = "hun", isDefault = true),
        MediaStream(6, "Subtitle", codec = "srt", language = "ger", isExternal = true),
    )

    @Test
    fun audioStartsOnTheDefaultFlaggedStreamElseTheFirst() {
        assertEquals(2, defaultAudioIndex(streams))
        assertEquals(1, defaultAudioIndex(streams.map { it.copy(isDefault = false) }))
        assertNull(defaultAudioIndex(streams.filter { it.type != "Audio" }))
    }

    @Test
    fun subtitlesStartOffWithoutPreferences() {
        assertNull(defaultSubtitleIndex(streams, SubtitlePrefs()))
        assertNull(defaultSubtitleIndex(streams, SubtitlePrefs(language = "", mode = "Default")))
    }

    @Test
    fun aPreferredLanguageSelectsItsFirstUnforcedSubtitle() {
        assertEquals(3, defaultSubtitleIndex(streams, SubtitlePrefs("eng", "Default")))
        assertEquals(3, defaultSubtitleIndex(streams, SubtitlePrefs("en", "Smart"))) // 639-1 against the server's 639-2
        assertEquals(5, defaultSubtitleIndex(streams, SubtitlePrefs("hu", "Default"))) // the forced one is only a fallback
        assertEquals(4, defaultSubtitleIndex(streams.filter { it.index != 5 }, SubtitlePrefs("hun", "Default")))
        assertNull(defaultSubtitleIndex(streams, SubtitlePrefs("jpn", "Default")))
    }

    @Test
    fun noneAlwaysOffAndAlwaysFallsBackToTheDefaultFlaggedOrFirst() {
        assertNull(defaultSubtitleIndex(streams, SubtitlePrefs("eng", "None")))
        assertEquals(5, defaultSubtitleIndex(streams, SubtitlePrefs("", "Always")))
        assertEquals(3, defaultSubtitleIndex(streams.map { it.copy(isDefault = false) }, SubtitlePrefs("", "Always")))
        assertEquals(5, defaultSubtitleIndex(streams, SubtitlePrefs("jpn", "Always")))
    }

    @Test
    fun onlyForcedTakesAForcedSubtitleOfTheLanguageThenAnyForcedOne() {
        assertEquals(4, defaultSubtitleIndex(streams, SubtitlePrefs("hun", "OnlyForced")))
        assertEquals(4, defaultSubtitleIndex(streams, SubtitlePrefs("eng", "OnlyForced")))
        assertNull(defaultSubtitleIndex(streams.map { it.copy(isForced = false) }, SubtitlePrefs("hun", "OnlyForced")))
    }

    @Test
    fun theWebsStoredPreferencesAreRead() {
        assertEquals(
            SubtitlePrefs("hun", "Always"),
            subtitlePrefsOf(mapOf("subtitleLanguagePreference" to "hun", "subtitleMode" to "Always")),
        )
        // Without the plain keys, the web's own JSON has them.
        assertEquals(
            SubtitlePrefs("eng", "OnlyForced"),
            subtitlePrefsOf(mapOf("jfUserPreferencesJson" to """{"home_sections":[],"subtitle_language":"eng","subtitle_mode":"OnlyForced"}""")),
        )
        // The plain keys win, as in the web.
        assertEquals(
            SubtitlePrefs("fre", "Default"),
            subtitlePrefsOf(mapOf("subtitleLanguagePreference" to "fre", "jfUserPreferencesJson" to """{"subtitle_language":"eng","subtitle_mode":"Default"}""")),
        )
        assertEquals(SubtitlePrefs(), subtitlePrefsOf(emptyMap()))
        assertEquals(SubtitlePrefs(), subtitlePrefsOf(mapOf("jfUserPreferencesJson" to "not json")))
    }
}

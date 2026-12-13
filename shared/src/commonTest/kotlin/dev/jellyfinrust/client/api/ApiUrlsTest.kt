package dev.jellyfinrust.client.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ApiUrlsTest {
    private val base = "http://s:8096"

    @Test
    fun imageWithTagAndHeight() {
        assertEquals(
            "http://s:8096/Items/i1/Images/Primary?fillWidth=300&fillHeight=450&quality=80&tag=t9",
            ApiUrls.image(base, "i1", tag = "t9", fillWidth = 300, fillHeight = 450),
        )
    }

    @Test
    fun imageWithoutTag() {
        assertEquals(
            "http://s:8096/Items/i1/Images/Backdrop?fillWidth=1280&quality=80",
            ApiUrls.image(base, "i1", type = "Backdrop", tag = null, fillWidth = 1280),
        )
    }

    @Test
    fun theTokenGoesInTheApiKeyParameter() {
        assertEquals("http://s:8096/Videos/i1/stream?static=true&ApiKey=t%2Fk%3D", ApiUrls.withApiKey("http://s:8096/Videos/i1/stream?static=true", base, "t/k="))
        assertEquals("http://s:8096/Videos/i1/i1/Subtitles/3/Stream.srt?ApiKey=tok", ApiUrls.withApiKey("http://s:8096/Videos/i1/i1/Subtitles/3/Stream.srt", base, "tok"))
        assertEquals("https://host/jellyfin/Videos/i1/stream?ApiKey=tok", ApiUrls.withApiKey("https://host/jellyfin/Videos/i1/stream", "https://host/jellyfin", "tok"))
    }

    @Test
    fun theTokenGoesOnlyIntoUrlsUnderTheServer() {
        val server = "https://host/jellyfin"
        assertNull(ApiUrls.withApiKey("https://host/other-app/Videos/i1/stream", server, "tok")) // same origin, another app
        assertNull(ApiUrls.withApiKey("https://host/jellyfin/../other-app/x", server, "tok"))
        assertNull(ApiUrls.withApiKey("https://host/jellyfin/Videos/..%2F..%2Fother-app/stream", server, "tok"))
        assertNull(ApiUrls.withApiKey("https://cdn.example/jellyfin/Videos/i1/stream", server, "tok"))
    }

    @Test
    fun streamWithAndWithoutSource() {
        assertEquals("http://s:8096/Videos/i1/stream?static=true&mediaSourceId=m1", ApiUrls.stream(base, "i1", "m1"))
        assertEquals("http://s:8096/Videos/i1/stream?static=true", ApiUrls.stream(base, "i1", null))
    }

    @Test
    fun subtitle() {
        assertEquals(
            "http://s:8096/Videos/i1/m1/Subtitles/3/Stream.srt",
            ApiUrls.subtitle(base, "i1", "m1", 3, "srt"),
        )
    }

    @Test
    fun subtitleFormats() {
        assertEquals("srt", ApiUrls.subtitleFormat("subrip"))
        assertEquals("srt", ApiUrls.subtitleFormat("srt"))
        assertEquals("srt", ApiUrls.subtitleFormat(null))
        assertEquals("ass", ApiUrls.subtitleFormat("ass"))
        assertEquals("ssa", ApiUrls.subtitleFormat("ssa"))
        assertEquals("vtt", ApiUrls.subtitleFormat("webvtt"))
        assertEquals("vtt", ApiUrls.subtitleFormat("VTT"))
        assertEquals("srt", ApiUrls.subtitleFormat("pgssub"))
    }
}

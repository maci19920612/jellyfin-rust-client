package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExoMappingTest {
    @Test
    fun subtitleTypesComeFromTheFileExtension() {
        assertEquals("application/x-subrip", subtitleMimeType("http://h/Videos/v/v/Subtitles/3/0/Stream.srt?ApiKey=t"))
        assertEquals("text/vtt", subtitleMimeType("/data/user/0/app/files/downloads/v/3.VTT"))
        assertEquals("text/x-ssa", subtitleMimeType("http://h/Videos/v/v/Subtitles/2/0/Stream.ass"))
        assertEquals("text/x-ssa", subtitleMimeType("x.ssa"))
        assertNull(subtitleMimeType("http://h/Videos/v/v/Subtitles/2/0/Stream.sup"))
    }

    @Test
    fun playbackStatesMapToTheAppsStatus() {
        // Media3's Player.STATE_IDLE = 1, STATE_BUFFERING = 2, STATE_READY = 3, STATE_ENDED = 4.
        assertEquals(PlayerStatus.Idle, exoStatus(playbackState = 1, playWhenReady = false, opened = false))
        assertEquals(PlayerStatus.Loading, exoStatus(playbackState = 1, playWhenReady = true, opened = true))
        assertEquals(PlayerStatus.Loading, exoStatus(playbackState = 2, playWhenReady = true, opened = true, loaded = false))
        assertEquals(PlayerStatus.Buffering, exoStatus(playbackState = 2, playWhenReady = true, opened = true, loaded = true))
        assertEquals(PlayerStatus.Playing, exoStatus(playbackState = 3, playWhenReady = true, opened = true, loaded = true))
        assertEquals(PlayerStatus.Paused, exoStatus(playbackState = 3, playWhenReady = false, opened = true, loaded = true))
        assertEquals(PlayerStatus.Paused, exoStatus(playbackState = 2, playWhenReady = false, opened = true, loaded = true))
        assertEquals(PlayerStatus.Ended, exoStatus(playbackState = 4, playWhenReady = true, opened = true, loaded = true))
    }
}

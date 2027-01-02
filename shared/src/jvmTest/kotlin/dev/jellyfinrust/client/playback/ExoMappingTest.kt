package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Test
    fun anExternalSubtitleIsIdentifiedByItsStreamIndex() {
        assertEquals("ext:7", externalTrackId(index = 7, position = 0))
        assertEquals(7, externalTrackIndex("ext:7"))
        assertEquals(7, externalTrackIndex("0:ext:7")) // Media3 may put a prefix before the id
        assertTrue(isExternalTrack(externalTrackId(index = null, position = 2)))
        assertNull(externalTrackIndex(externalTrackId(index = null, position = 2))) // no identity, just external
        assertNull(externalTrackIndex("3"))
        assertNull(externalTrackIndex(null))
        assertFalse(isExternalTrack("3"))
    }

    @Test
    fun decoderTroubleIsADecodeFailureAndNetworkTroubleIsNot() {
        for (code in listOf(4001, 4002, 4003, 4004, 4005, 3003)) assertTrue(isDecodeFailureCode(code), "$code")
        for (code in listOf(1000, 2001, 2004, 2005, 3001, 3002, 4006, 5001, 6000)) assertTrue(!isDecodeFailureCode(code), "$code")
    }

    @Test
    fun aVideoNoDecoderTakesIsAFailureOnlyForAStreamedFile() {
        // Media3 plays such a file as sound alone, without an error: a stream is moved to a transcode, a download plays as before.
        assertTrue(videoWithoutDecoder(remote = true, videoTracks = 1, videoDecodable = false))
        assertTrue(!videoWithoutDecoder(remote = false, videoTracks = 1, videoDecodable = false))
        // A decoder takes it (a format only past its stated limits is still tried), or there is no video at all (audio, or tracks not listed yet): nothing is wrong.
        // Whether a track is selected plays no part: none is while the app is in the background.
        assertTrue(!videoWithoutDecoder(remote = true, videoTracks = 1, videoDecodable = true))
        assertTrue(!videoWithoutDecoder(remote = true, videoTracks = 0, videoDecodable = false))
    }

    @Test
    fun aPlayerHeldBackForACallWaitsForTheSound() {
        assertTrue(exoWaitsForSound(playbackState = 3, playWhenReady = true, suppressed = true))
        assertTrue(!exoWaitsForSound(playbackState = 3, playWhenReady = true, suppressed = false))
        // Paused, buffering or ended, it makes no sound for a reason of its own.
        assertTrue(!exoWaitsForSound(playbackState = 3, playWhenReady = false, suppressed = true))
        assertTrue(!exoWaitsForSound(playbackState = 2, playWhenReady = true, suppressed = true))
        assertTrue(!exoWaitsForSound(playbackState = 4, playWhenReady = true, suppressed = true))
        assertEquals(PlayerStatus.Playing, exoStatus(3, playWhenReady = true, opened = true, loaded = true)) // the screen shows it as before
    }

    @Test
    fun aStreamKeepsTheWifiAwakeOnlyWhereThatHoldsWithTheScreenOff() {
        assertEquals(true, streamKeepsWifiAwake(androidApi = 26))
        assertEquals(true, streamKeepsWifiAwake(androidApi = 33))
        assertEquals(false, streamKeepsWifiAwake(androidApi = 34))
    }
}

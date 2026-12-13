package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MpvStateReducerTest {
    private val reducer = MpvStateReducer()

    /** A file that has loaded and is playing. */
    private fun playing(): PlayerState {
        var s = reducer.onOpen(PlayerState())
        s = reducer.onStartFile(s)
        s = reducer.onFileLoaded(s)
        return reducer.onProperty(s, "pause", false)
    }

    @Test
    fun opensAsLoadingUntilTheFileLoads() {
        val opened = reducer.onOpen(PlayerState(positionMs = 5_000, error = "old"))
        assertEquals(PlayerStatus.Loading, opened.status)
        assertNull(opened.error)
        assertEquals(PlayerStatus.Loading, reducer.onProperty(opened, "pause", false).status)
        assertEquals(PlayerStatus.Playing, playing().status)
    }

    @Test
    fun openingShowsTheStartPositionUntilMpvReportsOne() {
        val opened = reducer.onOpen(PlayerState(positionMs = 99_000), startPositionMs = 751_000)
        assertEquals(751_000, opened.positionMs)
        assertEquals(751_000, reducer.onProperty(opened, "time-pos", null).positionMs)
    }

    @Test
    fun timePosInMilliseconds() {
        assertEquals(12_500, reducer.onProperty(playing(), "time-pos", 12.5).positionMs)
    }

    @Test
    fun unavailableTimePosKeepsThePosition() {
        val s = reducer.onProperty(playing(), "time-pos", 12.5)
        assertEquals(12_500, reducer.onProperty(s, "time-pos", null).positionMs)
    }

    @Test
    fun durationVolumeAndMute() {
        var s = reducer.onProperty(playing(), "duration", 6_720.25)
        assertEquals(6_720_250, s.durationMs)
        s = reducer.onProperty(s, "volume", 55.4)
        assertEquals(55, s.volume)
        s = reducer.onProperty(s, "mute", true)
        assertEquals(true, s.muted)
    }

    @Test
    fun videoSizeFromDisplayDimensions() {
        var s = reducer.onProperty(playing(), "dwidth", 1920L)
        s = reducer.onProperty(s, "dheight", 1080L)
        assertEquals(1920 to 1080, s.videoWidth to s.videoHeight)
    }

    @Test
    fun pauseAndResume() {
        val paused = reducer.onProperty(playing(), "pause", true)
        assertEquals(PlayerStatus.Paused, paused.status)
        assertEquals(PlayerStatus.Playing, reducer.onProperty(paused, "pause", false).status)
    }

    @Test
    fun pausedForCacheIsBuffering() {
        val buffering = reducer.onProperty(playing(), "paused-for-cache", true)
        assertEquals(PlayerStatus.Buffering, buffering.status)
        assertEquals(PlayerStatus.Playing, reducer.onProperty(buffering, "paused-for-cache", false).status)
    }

    @Test
    fun eofReachedIsEnded() {
        var s = reducer.onProperty(playing(), "pause", true) // keep-open pauses at the end
        s = reducer.onProperty(s, "eof-reached", true)
        assertEquals(PlayerStatus.Ended, s.status)
        // Seeking back leaves the end: paused again.
        assertEquals(PlayerStatus.Paused, reducer.onProperty(s, "eof-reached", false).status)
    }

    @Test
    fun endFileErrorIsAnError() {
        val s = reducer.onEndFile(playing(), MpvConstants.END_FILE_REASON_ERROR, -13)
        assertEquals(PlayerStatus.Error, s.status)
        assertEquals("Couldn't play this file.", s.error)
        // Later property changes don't hide the error.
        assertEquals(PlayerStatus.Error, reducer.onProperty(s, "pause", false).status)
    }

    @Test
    fun endFileEofIsEnded() {
        assertEquals(PlayerStatus.Ended, reducer.onEndFile(playing(), MpvConstants.END_FILE_REASON_EOF, 0).status)
    }

    @Test
    fun endFileStopIsIdle() {
        assertEquals(PlayerStatus.Idle, reducer.onEndFile(playing(), MpvConstants.END_FILE_REASON_STOP, 0).status)
    }

    @Test
    fun tracksAreSplitByType() {
        val audio = listOf(Track(1, null, "eng", "aac", selected = true, external = false))
        val subs = listOf(Track(1, "English (embedded)", "eng", "subrip", selected = false, external = false))
        val s = reducer.onTracks(playing(), audio, subs)
        assertEquals(audio, s.audioTracks)
        assertEquals(subs, s.subtitleTracks)
    }

    @Test
    fun trackLabelFallsBack() {
        assertEquals("Commentary", Track(2, "Commentary", "eng", null, false, false).label())
        assertEquals("eng", Track(2, null, "eng", null, false, false).label())
        assertEquals("Track 2", Track(2, null, null, null, false, false).label())
    }
}

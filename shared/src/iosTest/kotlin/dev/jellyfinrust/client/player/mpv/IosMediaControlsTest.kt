package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.Artwork
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import platform.Foundation.NSNumber
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommandCenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IosMediaControlsTest {
    private val episode = NowPlaying("S1:E2 · Two", "Series", null, NowPlayingStatus.Playing, positionMs = 12_500, durationMs = 90_000, hasPrevious = true, hasNext = true)

    private fun Map<Any?, Any?>.seconds(key: String?) = (this[key] as NSNumber).doubleValue

    @Test
    fun aPlayingEpisodeIsToldWithItsSeriesLengthAndPositionRunning() {
        val info = nowPlayingInfo(episode)
        assertEquals("S1:E2 · Two", info[MPMediaItemPropertyTitle])
        assertEquals("Series", info[MPMediaItemPropertyArtist])
        assertEquals(90.0, info.seconds(MPMediaItemPropertyPlaybackDuration))
        assertEquals(12.5, info.seconds(MPNowPlayingInfoPropertyElapsedPlaybackTime))
        assertEquals(1.0, info.seconds(MPNowPlayingInfoPropertyPlaybackRate))
    }

    @Test
    fun whatDoesNotPlayStandsStill() {
        assertEquals(0.0, nowPlayingInfo(episode.copy(status = NowPlayingStatus.Paused)).seconds(MPNowPlayingInfoPropertyPlaybackRate))
        assertEquals(0.0, nowPlayingInfo(episode.copy(status = NowPlayingStatus.Loading)).seconds(MPNowPlayingInfoPropertyPlaybackRate))
    }

    /** A 1×1 PNG. */
    private val png = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1, 8, 2, 0, 0, 0, -112, 119, 83, -34, 0, 0, 0, 12, 73, 68, 65, 84, 120, -100, 99, -8, -49, -64, 0, 0, 3, 1, 1, 0, -55, -2, -110, -17, 0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126)

    @Test
    fun aPlaybackIsShownWithAndWithoutAPictureAndTakenAwayAgain() {
        // No lock screen to look at here: this only shows that the system's calls are made as it expects them.
        val asked = mutableListOf<RemoteCommand>()
        val session = IosMediaControls().open { asked += it }
        session.update(episode)
        assertEquals("S1:E2 · Two", MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo?.get(MPMediaItemPropertyTitle))
        session.update(episode.copy(artwork = Artwork(png), status = NowPlayingStatus.Paused))
        assertTrue(MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo?.get(MPMediaItemPropertyArtwork) is MPMediaItemArtwork)
        session.update(episode.copy(artwork = Artwork(byteArrayOf(1, 2, 3)))) // bytes that are no picture
        assertEquals(null, MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo?.get(MPMediaItemPropertyArtwork))
        session.update(episode.copy(artwork = Artwork(ByteArray(0)), hasNext = false, hasPrevious = false, durationMs = 0))
        val center = MPRemoteCommandCenter.sharedCommandCenter()
        assertTrue(center.playCommand.enabled && center.pauseCommand.enabled && center.skipForwardCommand.enabled)
        assertTrue(!center.nextTrackCommand.enabled && !center.previousTrackCommand.enabled && !center.changePlaybackPositionCommand.enabled)
        assertEquals(listOf(30.0), center.skipForwardCommand.preferredIntervals.map { (it as NSNumber).doubleValue })
        assertEquals(listOf(10.0), center.skipBackwardCommand.preferredIntervals.map { (it as NSNumber).doubleValue })
        session.close()
        session.close()
        assertEquals(null, MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo)
        session.update(episode) // a late state shows nothing
        assertEquals(null, MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aFilmHasNoSecondLineAndAnUnknownLengthIsLeftOut() {
        val info = nowPlayingInfo(episode.copy(subtitle = null, durationMs = 0))
        assertTrue(MPMediaItemPropertyArtist !in info)
        assertTrue(MPMediaItemPropertyPlaybackDuration !in info)
    }
}

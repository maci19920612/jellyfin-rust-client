package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.playback.Artwork
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerRemoteTest {
    private val film = movie("m1", "Test Movie")

    private fun status(status: PlayerStatus, failed: Boolean = false, starting: Boolean = false, continues: Boolean = false) =
        nowPlaying(film, null, PlayerState(status = status), failed, starting, hasPrevious = false, hasNext = continues, continues = continues).status

    @Test
    fun aFilmShowsItsNameAlone() {
        assertEquals("Test Movie" to null, nowPlayingTitles(film))
    }

    @Test
    fun anEpisodeShowsItsNumbersAndNameUnderItsSeries() {
        assertEquals("S2:E3 · The Name" to "Series s1", nowPlayingTitles(episode("e1", season = 2, number = 3, name = "The Name")))
    }

    @Test
    fun anEpisodeWithoutASeriesNameShowsItsNameAlone() {
        assertEquals("The Name" to null, nowPlayingTitles(episode("e1", name = "The Name").copy(seriesName = null)))
    }

    @Test
    fun thePlayersStateIsShown() {
        val picture = Artwork(byteArrayOf(1))
        val now = nowPlaying(
            episode("e1", name = "Pilot"), picture, PlayerState(status = PlayerStatus.Playing, positionMs = 12_000, durationMs = 90_000),
            failed = false, starting = false, hasPrevious = true, hasNext = false, continues = false,
        )
        assertEquals("S1:E1 · Pilot", now.title)
        assertEquals("Series s1", now.subtitle)
        assertEquals(picture, now.artwork)
        assertEquals(NowPlayingStatus.Playing, now.status)
        assertEquals(12_000, now.positionMs)
        assertEquals(90_000, now.durationMs)
        assertEquals(true, now.hasPrevious)
        assertEquals(false, now.hasNext)
    }

    @Test
    fun whatWillPlayByItselfIsLoadingAndWhatWaitsForTheUserIsPaused() {
        assertEquals(NowPlayingStatus.Playing, status(PlayerStatus.Playing))
        assertEquals(NowPlayingStatus.Paused, status(PlayerStatus.Paused))
        assertEquals(NowPlayingStatus.Loading, status(PlayerStatus.Buffering))
        assertEquals(NowPlayingStatus.Loading, status(PlayerStatus.Loading))
        assertEquals(NowPlayingStatus.Loading, status(PlayerStatus.Idle)) // between two streams: the next is on its way
        assertEquals(NowPlayingStatus.Paused, status(PlayerStatus.Error))
        assertEquals(NowPlayingStatus.Paused, status(PlayerStatus.Idle, failed = true))
        assertEquals(NowPlayingStatus.Paused, status(PlayerStatus.Playing, failed = true))
    }

    @Test
    fun aPlayerThatWaitsForTheSoundIsLoadingAndNotPlaying() {
        // During a phone call the position stands still: "playing" would let the system count it on.
        fun held(status: PlayerStatus) = nowPlaying(film, null, PlayerState(status = status, waitsForSound = true), failed = false, starting = false, hasPrevious = false, hasNext = false, continues = false).status
        assertEquals(NowPlayingStatus.Loading, held(PlayerStatus.Playing))
        assertEquals(NowPlayingStatus.Paused, held(PlayerStatus.Paused)) // paused meanwhile: it waits for the user now
    }

    @Test
    fun theEndIsTheEndUnlessTheNextEpisodeFollows() {
        assertEquals(NowPlayingStatus.Ended, status(PlayerStatus.Ended))
        assertEquals(NowPlayingStatus.Loading, status(PlayerStatus.Ended, continues = true)) // the app must stay alive for it
        assertEquals(NowPlayingStatus.Paused, status(PlayerStatus.Ended, failed = true))
    }

    @Test
    fun aStreamBeingStartedIsLoadingWhateverThePlayerSaysOfTheLastOne() {
        assertEquals(NowPlayingStatus.Loading, status(PlayerStatus.Ended, starting = true))
        assertEquals(NowPlayingStatus.Loading, status(PlayerStatus.Paused, starting = true))
        assertEquals(NowPlayingStatus.Loading, status(PlayerStatus.Idle, starting = true))
        assertEquals(NowPlayingStatus.Paused, status(PlayerStatus.Idle, failed = true, starting = true))
    }

    @Test
    fun playAndPauseDoWhatThePlayButtonWouldAndNothingWhenAlreadyThere() {
        assertEquals(PlayerAction.TogglePause, remotePlayerAction(RemoteCommand.Play, PlayerStatus.Paused))
        assertEquals(PlayerAction.TogglePause, remotePlayerAction(RemoteCommand.Play, PlayerStatus.Ended)) // plays again
        assertNull(remotePlayerAction(RemoteCommand.Play, PlayerStatus.Playing))
        assertNull(remotePlayerAction(RemoteCommand.Play, PlayerStatus.Buffering))
        assertNull(remotePlayerAction(RemoteCommand.Play, PlayerStatus.Loading))
        assertEquals(PlayerAction.TogglePause, remotePlayerAction(RemoteCommand.Pause, PlayerStatus.Playing))
        assertEquals(PlayerAction.TogglePause, remotePlayerAction(RemoteCommand.Pause, PlayerStatus.Buffering))
        assertNull(remotePlayerAction(RemoteCommand.Pause, PlayerStatus.Paused))
        assertNull(remotePlayerAction(RemoteCommand.Pause, PlayerStatus.Ended))
        assertEquals(PlayerAction.TogglePause, remotePlayerAction(RemoteCommand.TogglePause, PlayerStatus.Paused))
        assertEquals(PlayerAction.TogglePause, remotePlayerAction(RemoteCommand.TogglePause, PlayerStatus.Playing))
    }

    @Test
    fun theOtherCommandsAreTheScreensButtons() {
        assertEquals(PlayerAction.SeekBy(-10_000), remotePlayerAction(RemoteCommand.SeekBy(-10_000), PlayerStatus.Playing))
        assertEquals(PlayerAction.NextEpisode, remotePlayerAction(RemoteCommand.Next, PlayerStatus.Playing))
        assertEquals(PlayerAction.PreviousEpisode, remotePlayerAction(RemoteCommand.Previous, PlayerStatus.Paused))
        assertEquals(PlayerAction.Close, remotePlayerAction(RemoteCommand.Stop, PlayerStatus.Playing))
        assertNull(remotePlayerAction(RemoteCommand.SeekTo(5_000), PlayerStatus.Playing)) // the seek bar's, not a button's
    }
}

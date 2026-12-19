package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaControlsTest {
    private val playing = NowPlaying("Film", null, null, NowPlayingStatus.Playing, positionMs = 10_000, durationMs = 60_000, hasPrevious = false, hasNext = false)

    @Test
    fun theFirstStateIsAlwaysShown() {
        assertTrue(mediaControlsOutdated(null, 0, playing))
    }

    @Test
    fun aPositionThatOnlyPlayedOnIsNotShownAgain() {
        assertFalse(mediaControlsOutdated(playing, elapsedMs = 500, playing.copy(positionMs = 10_500)))
        // The player's position comes late and in steps: a second off is still playing on.
        assertFalse(mediaControlsOutdated(playing, elapsedMs = 30_000, playing.copy(positionMs = 39_200)))
    }

    @Test
    fun aSeekIsShown() {
        assertTrue(mediaControlsOutdated(playing, elapsedMs = 500, playing.copy(positionMs = 40_000)))
        assertTrue(mediaControlsOutdated(playing, elapsedMs = 500, playing.copy(positionMs = 0)))
    }

    @Test
    fun aPlayingPositionThatStoodStillIsShown() {
        assertTrue(mediaControlsOutdated(playing, elapsedMs = 5_000, playing))
    }

    @Test
    fun aPausedPositionDoesNotRunOn() {
        val paused = playing.copy(status = NowPlayingStatus.Paused)
        assertFalse(mediaControlsOutdated(paused, elapsedMs = 60_000, paused))
        assertTrue(mediaControlsOutdated(paused, elapsedMs = 60_000, paused.copy(positionMs = 20_000)))
    }

    @Test
    fun everyOtherChangeIsShown() {
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(status = NowPlayingStatus.Paused)))
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(status = NowPlayingStatus.Loading)))
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(title = "Other")))
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(subtitle = "Series")))
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(durationMs = 61_000)))
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(hasNext = true)))
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(hasPrevious = true)))
        assertTrue(mediaControlsOutdated(playing, 0, playing.copy(artwork = Artwork(byteArrayOf(1)))))
    }

    @Test
    fun aPictureIsItselfOnly() {
        val picture = Artwork(byteArrayOf(1, 2))
        assertEquals(picture, picture)
        assertNotEquals(picture, Artwork(byteArrayOf(1, 2)))
    }

    @Test
    fun anItemShowsItsOwnPicture() {
        assertEquals("http://h/Items/m1/Images/Primary?fillWidth=480&quality=80&tag=tag-m1", artworkUrl("http://h", movie("m1")))
        assertEquals("http://h/Items/e1/Images/Primary?fillWidth=320&quality=80&tag=thumb-e1", artworkUrl("http://h", episode("e1"), widthPx = 320))
    }

    @Test
    fun anEpisodeWithoutAPictureShowsItsSeries() {
        val bare = episode("e1", seriesId = "s9").copy(imageTags = emptyMap())
        assertEquals("http://h/Items/s9/Images/Primary?fillWidth=480&quality=80&tag=tag-s9", artworkUrl("http://h", bare))
    }

    @Test
    fun anItemWithoutAnyPictureShowsNone() {
        assertNull(artworkUrl("http://h", BaseItemDto(id = "m1", name = "Film", type = "Movie")))
        assertNull(artworkUrl("http://h", episode("e1").copy(imageTags = emptyMap(), seriesPrimaryImageTag = null)))
    }

    @Test
    fun theSessionsPlaylistHasThePlayingItemAfterThePreviousEpisodesStandIn() {
        assertEquals(0, sessionItemIndex(null))
        assertEquals(0, sessionItemIndex(playing))
        assertEquals(0, sessionItemIndex(playing.copy(hasNext = true)))
        assertEquals(1, sessionItemIndex(playing.copy(hasPrevious = true)))
        assertEquals(1, sessionItemIndex(playing.copy(hasPrevious = true, hasNext = true)))
    }

    @Test
    fun aSessionSeekInsideTheItemIsASeekAndOneToAnotherEntryChangesTheEpisode() {
        val middle = playing.copy(hasPrevious = true, hasNext = true)
        assertEquals(RemoteCommand.SeekTo(42_000), sessionSeekCommand(middle, itemIndex = 1, positionMs = 42_000))
        assertEquals(RemoteCommand.SeekTo(0), sessionSeekCommand(middle, itemIndex = 1, positionMs = null)) // "to the start"
        assertEquals(RemoteCommand.SeekTo(0), sessionSeekCommand(middle, itemIndex = 1, positionMs = -5))
        assertEquals(RemoteCommand.Next, sessionSeekCommand(middle, itemIndex = 2, positionMs = null))
        assertEquals(RemoteCommand.Previous, sessionSeekCommand(middle, itemIndex = 0, positionMs = null))
        // Without a previous episode the playing item is the first entry.
        assertEquals(RemoteCommand.SeekTo(7_000), sessionSeekCommand(playing.copy(hasNext = true), itemIndex = 0, positionMs = 7_000))
        assertEquals(RemoteCommand.Next, sessionSeekCommand(playing.copy(hasNext = true), itemIndex = 1, positionMs = 0))
    }

    @Test
    fun theServiceIsStartedForWhatPlaysOrIsAboutTo() {
        assertEquals(ServiceStart.Plain, playbackServiceStart(NowPlayingStatus.Playing, running = false, refused = false))
        assertEquals(ServiceStart.Plain, playbackServiceStart(NowPlayingStatus.Loading, running = false, refused = false))
        // What waits for the user needs none: Android has ended it, and may refuse another.
        assertEquals(ServiceStart.None, playbackServiceStart(NowPlayingStatus.Paused, running = false, refused = false))
        assertEquals(ServiceStart.None, playbackServiceStart(NowPlayingStatus.Paused, running = false, refused = true))
    }

    @Test
    fun aServiceRefusedInTheBackgroundIsStartedAsAForegroundOne() {
        // Play pressed on a headset long after the pause: the app is in the background, where only a foreground service may start.
        assertEquals(ServiceStart.Foreground, playbackServiceStart(NowPlayingStatus.Playing, running = false, refused = true))
        assertEquals(ServiceStart.Foreground, playbackServiceStart(NowPlayingStatus.Loading, running = false, refused = true))
    }

    @Test
    fun anEndedPlaybackNeedsNoServiceAndLeavesTheForegroundAtOnce() {
        assertEquals(ServiceStart.None, playbackServiceStart(NowPlayingStatus.Ended, running = false, refused = false))
        assertEquals(ServiceStart.None, playbackServiceStart(NowPlayingStatus.Ended, running = false, refused = true))
        assertEquals(0, foregroundLingerMs(NowPlayingStatus.Ended, pausedMs = 600_000))
        // A pause stays, to be played on from the notification; so does whatever still plays or loads, should it stop.
        for (status in NowPlayingStatus.entries - NowPlayingStatus.Ended) assertEquals(600_000, foregroundLingerMs(status, pausedMs = 600_000), "$status")
    }

    @Test
    fun theEndStandsStillInTheControlsAsAPauseDoes() {
        val ended = playing.copy(status = NowPlayingStatus.Ended, positionMs = 60_000)
        assertTrue(mediaControlsOutdated(playing, 0, ended))
        assertFalse(mediaControlsOutdated(ended, 30_000, ended))
    }

    @Test
    fun aRunningServiceIsNotStartedAgain() {
        for (status in NowPlayingStatus.entries) for (refused in listOf(false, true)) {
            assertEquals(ServiceStart.None, playbackServiceStart(status, running = true, refused = refused), "$status $refused")
        }
    }

    @Test
    fun aStartThatFindsTheServiceOutOfTheForegroundMayOweANotification() {
        assertEquals(ServiceStartArrival.MayOwe, playbackServiceStartArrived(stopped = false, finished = false) { false })
    }

    @Test
    fun aStartThatFindsTheServiceInTheForegroundOwesNothing() {
        // Media3's own, for every update of its notification: no wait begins, and one that runs is over.
        assertEquals(ServiceStartArrival.OwesNothing, playbackServiceStartArrived(stopped = false, finished = false) { true })
    }

    @Test
    fun aStartThatArrivesAfterTheEndGetsItsNotificationAndStopsTheService() {
        // Whether Media3 still has it in the foreground is not asked: its sessions are gone.
        assertEquals(ServiceStartArrival.NotifyAndStop, playbackServiceStartArrived(stopped = false, finished = true) { error("not asked") })
    }

    @Test
    fun aStartThatArrivesAfterAndroidTookTheStopIsIgnored() {
        assertEquals(ServiceStartArrival.Ignore, playbackServiceStartArrived(stopped = true, finished = true) { error("not asked") })
        assertEquals(ServiceStartArrival.Ignore, playbackServiceStartArrived(stopped = true, finished = false) { error("not asked") })
    }

    @Test
    fun onlyAServiceOutOfTheForegroundThatMayOweANotificationShowsTheEmptyOne() {
        assertTrue(playbackServiceOwesNotification(mayOwe = true, inForeground = false))
        // In the foreground its notification is seen: an item that ends there shows no empty one.
        assertFalse(playbackServiceOwesNotification(mayOwe = true, inForeground = true))
        // It was in the foreground at its last start, or has shown the empty one since: a player closed after its end shows none.
        assertFalse(playbackServiceOwesNotification(mayOwe = false, inForeground = false))
        assertFalse(playbackServiceOwesNotification(mayOwe = false, inForeground = true))
    }

    @Test
    fun theServiceStopsOnlyWhenNoStartIsOnItsWayOnceOneHasArrived() {
        assertEquals(ServiceStop.UnlessAStartIsOnItsWay, playbackServiceStop(lastStartId = 1))
        assertEquals(ServiceStop.UnlessAStartIsOnItsWay, playbackServiceStop(lastStartId = 7))
        // Before the first start there is no id to ask Android with.
        assertEquals(ServiceStop.Now, playbackServiceStop(lastStartId = 0))
    }

    @Test
    fun noControlsTakeEverythingAndDoNothing() {
        val session = NoMediaControls.open { error("no command comes from nowhere") }
        session.update(playing)
        session.close()
    }
}

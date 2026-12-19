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
    fun noControlsTakeEverythingAndDoNothing() {
        val session = NoMediaControls.open { error("no command comes from nowhere") }
        session.update(playing)
        session.close()
    }
}

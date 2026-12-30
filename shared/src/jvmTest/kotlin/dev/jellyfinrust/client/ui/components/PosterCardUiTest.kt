package dev.jellyfinrust.client.ui.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.testing.testSession
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class PosterCardUiTest {
    @Test
    fun longTitleIsEllipsizedToOneLine() = runComposeUiTest {
        val title = "A very long movie title that cannot possibly fit on one line of a poster card"
        setContent { JellyfinTheme { PosterCard(title, "2020", null, null, false) {} } }
        val layouts = mutableListOf<TextLayoutResult>()
        val measured = onNodeWithText(title).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        assertEquals(true, measured)
        assertEquals(1, layouts.single().lineCount)
    }

    @Test
    fun missingImageShowsInitial() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("Zebra", null, null, null, false) {} } }
        onNodeWithText("Z").assertExists()
    }

    @Test
    fun aDownloadedCardIsReadAsItsTitleWithADownloadedState() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("Perf Clip", "2021", null, null, downloaded = true) {} } }

        val card = onNodeWithTag("poster.Perf Clip")
        card.assertTextContains("Perf Clip")
        card.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Downloaded"))
        // The badge must not stand in for the card's name (screen readers announced only "Downloaded").
        onAllNodesWithContentDescription("Downloaded", useUnmergedTree = true).assertCountEquals(0)
        onNodeWithTag("poster.downloaded", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aCardNotDownloadedHasNoDownloadedState() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("Perf Clip", "2021", null, null, downloaded = false) {} } }
        onNodeWithTag("poster.Perf Clip").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }

    @Test
    fun progressBarShownWhenPartlyWatched() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("M", null, null, 0.4f, false) {} } }
        onNodeWithTag("poster.progress").assertExists()
    }

    @Test
    fun aPlayedCardShowsTheWatchedCheck() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("M", null, null, null, false, played = true) {} } }
        onNodeWithTag("poster.played", useUnmergedTree = true).assertExists()
    }

    @Test
    fun anUnplayedCardHasNoWatchedCheck() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("M", null, null, 0.4f, false) {} } }
        onNodeWithTag("poster.played", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aPlayedAndDownloadedCardShowsBothBadges() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("M", null, null, null, downloaded = true, played = true) {} } }
        onNodeWithTag("poster.played", useUnmergedTree = true).assertExists()
        onNodeWithTag("poster.downloaded", useUnmergedTree = true).assertExists()
    }

    @Test
    fun playedMeansTheServerFlag() {
        assertEquals(true, isPlayed(movie("m1").copy(userData = UserItemDataDto(played = true))))
        assertEquals(false, isPlayed(movie("m1")))
        assertEquals(false, isPlayed(movie("m1").copy(userData = null)))
    }

    @Test
    fun posterModelUsesServerResizing() {
        assertEquals(
            "http://h/Items/m1/Images/Primary?fillWidth=300&fillHeight=450&quality=80&tag=tag-m1",
            posterModel(testSession, movie("m1"), widthPx = 300),
        )
    }

    @Test
    fun episodePosterUsesSeriesPoster() {
        assertEquals(
            "http://h/Items/s1/Images/Primary?fillWidth=300&fillHeight=450&quality=80&tag=tag-s1",
            posterModel(testSession, episode("e1"), widthPx = 300),
        )
    }

    @Test
    fun anEpisodeWithoutTheSeriesPosterTagStillUsesTheSeriesPoster() {
        // rust-impl sends SeriesId but no SeriesPrimaryImageTag: the episode's own 16:9 still,
        // cropped to 2:3, would show a blurry close-up.
        assertEquals(
            "http://h/Items/s1/Images/Primary?fillWidth=300&fillHeight=450&quality=80",
            posterModel(testSession, episode("e1").copy(seriesPrimaryImageTag = null, imageTags = mapOf("Primary" to "tag-e1")), widthPx = 300),
        )
    }

    @Test
    fun anEpisodeWithoutAStillTagAsksForItUntagged() {
        // An older rust-impl lists no Primary tag for an episode, yet makes the still when asked (as the web does).
        val e = episode("e1").copy(imageTags = emptyMap())
        assertEquals(
            "http://h/Items/e1/Images/Primary?fillWidth=300&fillHeight=168&quality=80",
            landscapeModel(testSession, e, widthPx = 300),
        )
        assertEquals(
            "http://h/Items/e1/Images/Primary?fillWidth=300&fillHeight=168&quality=80",
            thumbModel(testSession, e, widthPx = 300),
        )
    }

    @Test
    fun aMovieWithNoBackdropOrThumbUsesItsTaggedPoster() {
        assertEquals(
            "http://h/Items/m1/Images/Primary?fillWidth=300&fillHeight=168&quality=80&tag=tag-m1",
            landscapeModel(testSession, movie("m1"), widthPx = 300),
        )
    }

    @Test
    fun aMovieOrSeriesWithNoTagsAsksForAnUntaggedBackdrop() {
        val expected = "http://h/Items/m1/Images/Backdrop?fillWidth=300&fillHeight=168&quality=80"
        assertEquals(expected, landscapeModel(testSession, movie("m1").copy(imageTags = emptyMap()), widthPx = 300))
        assertEquals(expected, landscapeModel(testSession, series("m1").copy(imageTags = emptyMap()), widthPx = 300))
    }

    @Test
    fun anItemOfAnotherTypeWithNoImageHasNoLandscapeOrThumbModel() {
        val folder = movie("m1").copy(type = "BoxSet", imageTags = emptyMap())
        assertNull(landscapeModel(testSession, folder, widthPx = 300))
        assertNull(thumbModel(testSession, movie("m1").copy(imageTags = emptyMap()), widthPx = 300))
    }

    @Test
    fun aBackdropWithoutATagIsAskedForUntaggedForAMovieOrSeries() {
        assertEquals(
            "http://h/Items/s1/Images/Backdrop?fillWidth=800&quality=80",
            backdropModel(testSession, series("s1").copy(imageTags = emptyMap()), widthPx = 800),
        )
        assertEquals(
            "http://h/Items/m1/Images/Backdrop?fillWidth=800&quality=80",
            backdropModel(testSession, movie("m1").copy(imageTags = emptyMap()), widthPx = 800),
        )
        assertNull(backdropModel(testSession, episode("e1"), widthPx = 800))
    }

    @Test
    fun aLibraryTileUsesItsOwnImageElseTheNewestItemsPoster() {
        val lib = library("l1", "Movies", "movies")
        assertEquals(
            "http://h/Items/l1/Images/Primary?fillWidth=400&fillHeight=225&quality=80&tag=t",
            libraryModel(testSession, lib.copy(imageTags = mapOf("Primary" to "t")), movie("m1"), widthPx = 400),
        )
        assertEquals(
            "http://h/Items/m1/Images/Primary?fillWidth=400&fillHeight=225&quality=80&tag=tag-m1",
            libraryModel(testSession, lib, movie("m1"), widthPx = 400),
        )
        assertEquals(
            "http://h/Items/s1/Images/Primary?fillWidth=400&fillHeight=225&quality=80",
            libraryModel(testSession, lib, series("s1").copy(imageTags = emptyMap()), widthPx = 400),
        )
        assertNull(libraryModel(testSession, lib, null, widthPx = 400))
    }

    @Test
    fun anUntaggedSeriesPosterIsAskedForUntagged() {
        // rust-impl lists a tag only once an image row exists, and makes provider art on the first request.
        assertEquals(
            "http://h/Items/s1/Images/Primary?fillWidth=300&fillHeight=450&quality=80",
            posterModel(testSession, series("s1").copy(imageTags = emptyMap()), widthPx = 300),
        )
    }

    @Test
    fun anItemOfAnotherTypeWithNoImageHasNoModel() {
        assertNull(posterModel(testSession, movie("m1").copy(type = "BoxSet", imageTags = emptyMap()), widthPx = 300))
        assertNull(posterFallbackId(movie("m1").copy(type = "BoxSet", imageTags = emptyMap())))
    }

    @Test
    fun posterAndLibraryFallbackIdsMatchTheModelsTargets() {
        assertEquals("m1", posterFallbackId(movie("m1")))
        assertEquals("s1", posterFallbackId(series("s1")))
        assertEquals("s1", posterFallbackId(episode("e1")))
        assertEquals("s1", posterFallbackId(episode("e1").copy(seriesPrimaryImageTag = null)))
        assertEquals("se1", posterFallbackId(dev.jellyfinrust.client.api.BaseItemDto(id = "se1", name = "Season 1", type = "Season", seriesId = "s1", imageTags = mapOf("Primary" to "t"))))
        assertEquals("se1", posterFallbackId(dev.jellyfinrust.client.api.BaseItemDto(id = "se1", name = "Season 1", type = "Season", seriesId = "s1")))

        val lib = library("l1", "Movies", "movies")
        assertEquals("l1", libraryFallbackId(lib.copy(imageTags = mapOf("Primary" to "t")), movie("m1")))
        assertEquals("m1", libraryFallbackId(lib, movie("m1")))
        assertNull(libraryFallbackId(lib, null))
    }

    @Test
    fun progressFromUserData() {
        assertEquals(0.5f, watchedFraction(movie("m1", positionTicks = 300_000_000, runtime = 600_000_000)))
        assertNull(watchedFraction(movie("m1")))
        // As the web: a bar only above 0.5 %.
        assertNull(watchedFraction(movie("m1", positionTicks = 2_900_000, runtime = 600_000_000))) // 0.48 %
        assertNull(watchedFraction(movie("m1", positionTicks = 3_000_000, runtime = 600_000_000))) // exactly 0.5 %
        assertEquals(0.006f, watchedFraction(movie("m1", positionTicks = 3_600_000, runtime = 600_000_000)))
    }
}

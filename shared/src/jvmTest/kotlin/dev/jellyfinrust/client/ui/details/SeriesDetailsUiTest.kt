package dev.jellyfinrust.client.ui.details

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SeriesDetailsUiTest {
    private val seasons = listOf(
        BaseItemDto(id = "season-1", name = "Season 1", type = "Season"),
        BaseItemDto(id = "season-2", name = "Season 2", type = "Season"),
    )
    private val data = SeriesData(series("s1", "Test Show"), seasons, "season-1", Loadable.Ready(listOf(episode("e1"), episode("e2", number = 2))))

    @Test
    fun switchingSeasonCallsBack() = runComposeUiTest {
        var selected: String? = null
        setContent { JellyfinTheme { SeriesDetailsContent(data, { null }, { selected = it }, {}) } }
        onNodeWithTag("season.Season 2").performClick()
        assertEquals("season-2", selected)
    }

    @Test
    fun showsEpisodesOfSelectedSeason() = runComposeUiTest {
        setContent { JellyfinTheme { SeriesDetailsContent(data, { null }, {}, {}) } }
        onNodeWithTag("episode.e1").assertExists()
        onNodeWithTag("episode.e2").assertExists()
    }

    @Test
    fun clickEpisodePlays() = runComposeUiTest {
        var played: String? = null
        setContent { JellyfinTheme { SeriesDetailsContent(data, { null }, {}, { played = it.id }) } }
        onNodeWithTag("episode.e2").performClick()
        assertEquals("e2", played)
    }

    @Test
    fun episodeErrorRetriesEvenWithoutSeasons() = runComposeUiTest {
        var retries = 0
        val flat = SeriesData(series("s1"), emptyList(), null, Loadable.Failed("Can't reach the server"))
        setContent { JellyfinTheme { SeriesDetailsContent(flat, { null }, {}, {}, onRetryEpisodes = { retries++ }) } }
        onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun seriesWithNoEpisodesSaysSo() = runComposeUiTest {
        val empty = SeriesData(series("s1"), emptyList(), null, Loadable.Ready(emptyList()))
        setContent { JellyfinTheme { SeriesDetailsContent(empty, { null }, {}, {}) } }
        onNodeWithText("No episodes yet").assertExists()
    }

    @Test
    fun reachingTheEndOfTheEpisodesAsksForMore() = runComposeUiTest {
        var asked = 0
        setContent { JellyfinTheme { SeriesDetailsContent(data.copy(moreEpisodes = true), { null }, {}, {}, onLoadMoreEpisodes = { asked++ }) } }
        waitForIdle()
        assertTrue(asked >= 1)
    }

    @Test
    fun failedPageShowsRetry() = runComposeUiTest {
        var asked = 0
        setContent {
            JellyfinTheme {
                SeriesDetailsContent(data.copy(moreEpisodes = true, moreEpisodesError = "Can't reach the server"), { null }, {}, {}, onLoadMoreEpisodes = { asked++ })
            }
        }
        onNodeWithText("Retry").performClick()
        assertEquals(1, asked)
    }

    @Test
    fun anEpisodeThatCannotBePlayedIsGreyedAndTapsDoNothing() = runComposeUiTest {
        val played = mutableListOf<String>()
        setContent { JellyfinTheme { SeriesDetailsContent(data, { null }, {}, { played += it.id }, available = { it.id == "e2" }) } }
        onNodeWithTag("episode.e1").assertIsNotEnabled().performClick()
        onNodeWithTag("episode.e2").assertIsEnabled().performClick()
        assertEquals(listOf("e2"), played)
    }

    private fun withRows(vararg rows: BaseItemDto) = data.copy(episodes = Loadable.Ready(rows.toList()))

    @Test
    fun restartAppearsOnAnEpisodeWithAResumePointAndPlaysItFromTheStart() = runComposeUiTest {
        val restarted = mutableListOf<String>()
        val played = mutableListOf<String>()
        setContent {
            JellyfinTheme {
                SeriesDetailsContent(withRows(episode("e1", positionTicks = 50_000_000), episode("e2")), { null }, {}, { played += it.id }, onRestartEpisode = { restarted += it.id })
            }
        }
        onNodeWithTag("episode.restart.e2").assertDoesNotExist()
        onNodeWithTag("episode.restart.e1").assertIsEnabled().performClick()
        assertEquals(listOf("e1"), restarted)
        assertEquals(emptyList(), played) // the restart is not a tap on the row
    }

    @Test
    fun theRestartButtonNamesItsEpisode() = runComposeUiTest {
        val first = episode("e1", positionTicks = 50_000_000)
        setContent { JellyfinTheme { SeriesDetailsContent(withRows(first, episode("e2", number = 2, positionTicks = 50_000_000)), { null }, {}, {}, onRestartEpisode = {}) } }
        onNodeWithTag("episode.restart.e1", useUnmergedTree = true).onChildren().onFirst()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Restart ${episodeLabel(first)} from the beginning")))
    }

    @Test
    fun restartOnAnEpisodeThatCannotBePlayedIsDisabled() = runComposeUiTest {
        val restarted = mutableListOf<String>()
        setContent {
            JellyfinTheme {
                SeriesDetailsContent(withRows(episode("e1", positionTicks = 50_000_000)), { null }, {}, {}, onRestartEpisode = { restarted += it.id }, available = { false })
            }
        }
        onNodeWithTag("episode.restart.e1").assertIsNotEnabled().performClick()
        assertEquals(emptyList(), restarted)
    }

    @Test
    fun aWatchedEpisodeShowsTheCheckAndAPartlyWatchedOneItsProgress() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                SeriesDetailsContent(withRows(episode("e1", played = true), episode("e2", positionTicks = 50_000_000), episode("e3")), { null }, {}, {})
            }
        }
        onNodeWithTag("episode.played.e1", useUnmergedTree = true).assertExists()
        onNodeWithTag("episode.progress.e1", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("episode.played.e2", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("episode.progress.e2", useUnmergedTree = true).assertExists()
        onNodeWithTag("episode.played.e3", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("episode.progress.e3", useUnmergedTree = true).assertDoesNotExist()
    }
}

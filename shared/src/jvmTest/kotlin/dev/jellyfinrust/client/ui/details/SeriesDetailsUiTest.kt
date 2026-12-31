package dev.jellyfinrust.client.ui.details

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.data.SeriesSource
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Text
import androidx.compose.ui.test.ComposeUiTest
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.ui.components.DownloadButton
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

    private val long = "A long overview that needs several lines on a phone, which must still wrap by words and not by letters. ".repeat(3)

    @Test
    fun onAPhoneTheTitleAndOverviewKeepTheirWidthInsteadOfWrappingPerLetter() = runComposeUiTest {
        val partlyWatched = SeriesData(series("s1", "Test Show").copy(overview = long), seasons, "season-1", Loadable.Ready(listOf(episode("e1", positionTicks = 50_000_000), episode("e2", number = 2, played = true))))
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 800.dp)) { SeriesDetailsContent(partlyWatched, { null }, {}, {}) } } }
        val title = onNodeWithTag("details.title").getUnclippedBoundsInRoot()
        val overview = onNodeWithTag("details.overview").getUnclippedBoundsInRoot()
        assertTrue(title.width >= 100.dp, "title is ${title.width} wide")
        assertTrue(title.height < 60.dp, "title is ${title.height} tall")
        assertTrue(overview.width >= 300.dp, "overview is ${overview.width} wide")
        assertTrue(overview.height < 300.dp, "overview is ${overview.height} tall")
    }

    @Test
    fun onAPhoneAnEpisodeRowFitsWithItsRestartOverlayAndWatchedBadge() = runComposeUiTest {
        val rows = SeriesData(series("s1"), seasons, "season-1", Loadable.Ready(listOf(episode("e1", name = "A Fairly Long Episode Name", positionTicks = 50_000_000), episode("e2", number = 2, played = true))))
        setContent {
            JellyfinTheme {
                Box(Modifier.size(400.dp, 800.dp)) {
                    SeriesDetailsContent(rows, { null }, {}, {}, episodeDownloadSlot = { Text("Download", Modifier.testTag("slot.${it.id}")) })
                }
            }
        }
        onNodeWithTag("episode.restart.e1").assertExists()
        onNodeWithTag("episode.played.e2", useUnmergedTree = true).assertExists()
        val row = onNodeWithTag("episode.e1").getUnclippedBoundsInRoot()
        assertTrue(row.width <= 400.dp, "row is ${row.width} wide")
        val slot = onNodeWithTag("slot.e1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(slot.right <= 400.dp, "download slot ends at ${slot.right}")
        val name = onNodeWithText("A Fairly Long Episode Name", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(name.width >= 120.dp, "episode name is ${name.width} wide")
    }

    @Test
    fun onAWideWindowThePosterStaysBesideTheTitle() = runComposeUiTest {
        val withOverview = SeriesData(series("s1", "Test Show").copy(overview = long), seasons, "season-1", Loadable.Ready(emptyList()))
        setContent { JellyfinTheme { Box(Modifier.size(1000.dp, 800.dp)) { SeriesDetailsContent(withOverview, { null }, {}, {}) } } }
        val title = onNodeWithTag("details.title").getUnclippedBoundsInRoot()
        assertTrue(title.left >= 200.dp, "title starts at ${title.left}") // right of the 200 dp poster
    }

    @Test
    fun aTabletInPortraitKeepsThePosterBesideTheTitleAndTheDownloadBesideTheEpisode() = runComposeUiTest {
        // 800 dp minus the 220 dp sidebar leaves 580 dp: wider than a phone, narrower than the 600 dp window limit.
        val withOverview = SeriesData(series("s1", "Test Show").copy(overview = long), seasons, "season-1", Loadable.Ready(listOf(episode("e1", name = "Pilot"))))
        setContent {
            JellyfinTheme {
                Box(Modifier.size(580.dp, 900.dp)) {
                    SeriesDetailsContent(withOverview, { null }, {}, {}, episodeDownloadSlot = { Box(Modifier.size(48.dp).testTag("slot.${it.id}")) })
                }
            }
        }
        assertTrue(onNodeWithTag("details.title").getUnclippedBoundsInRoot().left >= 200.dp, "the poster is above the title")
        val slot = onNodeWithTag("slot.e1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val name = onNodeWithText("Pilot", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(name.left >= 200.dp, "the episode row is the phone's: the title starts at ${name.left}")
        assertTrue(slot.left > name.right, "the download sits below the title, not beside the row")
    }

    @Test
    fun onAPhoneTheDownloadSitsAtTheEndOfTheTitleRowAndTheRowStaysShort() = runComposeUiTest {
        val rows = SeriesData(series("s1"), seasons, "season-1", Loadable.Ready(listOf(episode("e1", name = "Pilot"))))
        setContent {
            JellyfinTheme {
                Box(Modifier.size(400.dp, 800.dp)) {
                    SeriesDetailsContent(rows, { null }, {}, {}, episodeDownloadSlot = { Box(Modifier.size(48.dp).testTag("slot.${it.id}")) })
                }
            }
        }
        val row = onNodeWithTag("episode.e1").getUnclippedBoundsInRoot()
        val slot = onNodeWithTag("slot.e1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(row.height < 110.dp, "the row is ${row.height} tall")
        assertTrue(slot.top < row.top + 72.dp, "the download is on its own line: ${slot.top}")
        assertTrue(slot.right <= 400.dp - 16.dp + 0.5.dp, "the download ends at ${slot.right}")
        assertTrue(slot.height >= 48.dp)
    }

    private fun ComposeUiTest.phoneRowWith(entity: DownloadEntity?, width: Int = 411) {
        val rows = SeriesData(series("s1"), seasons, "season-1", Loadable.Ready(listOf(episode("e1", name = "A Fairly Long Episode Title Here"))))
        setContent {
            JellyfinTheme {
                Box(Modifier.size(width.dp, 800.dp)) {
                    SeriesDetailsContent(rows, { null }, {}, {}, episodeDownloadSlot = {
                        DownloadButton(it.id, entity, {}, {}, {}, {}, {}, compact = true)
                    })
                }
            }
        }
    }

    @Test
    fun onAPhoneTheEpisodeTitleKeepsItsWidthInEveryDownloadState() = runComposeUiTest {
        // The title's width in each state of the real control; the wider ones go on a line of their own.
        val states = mapOf(
            "none" to null,
            "queued" to downloadRow("e1", DownloadState.Queued),
            "downloading" to downloadRow("e1", DownloadState.Downloading, done = 400),
            "downloading, size unknown" to downloadRow("e1", DownloadState.Downloading, done = 400, total = 0),
            "paused" to downloadRow("e1", DownloadState.Paused, done = 400),
            "done" to downloadRow("e1", DownloadState.Done, done = 1000),
            "failed" to downloadRow("e1", DownloadState.Failed, error = "No space"),
        )
        for ((name, entity) in states) {
            runComposeUiTest {
                phoneRowWith(entity, width = 411)
                val title = onNodeWithText("A Fairly Long Episode Title Here", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertTrue(title.width >= 150.dp, "$name: the title is ${title.width} wide")
            }
            runComposeUiTest {
                phoneRowWith(entity, width = 360)
                val control = onNodeWithTag("download.e1", useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertTrue(control.right <= 360.dp, "$name: the control ends at ${control.right} on a 360 dp phone")
            }
        }
    }

    @Test
    fun theSeasonDownloadSitsBelowTheSeasonsWhichHaveTheWholeWidth() {
        for ((width, gutter) in listOf(402 to 16, 1200 to 32)) runComposeUiTest {
            val many = data.copy(seasons = (1..20).map { BaseItemDto(id = "season-$it", name = "Season $it", type = "Season") })
            setContent {
                JellyfinTheme {
                    Box(Modifier.requiredSize(width.dp, 874.dp)) {
                        SeriesDetailsContent(many, { null }, {}, {}, seasonDownloadSlot = { Box(Modifier.size(150.dp, 40.dp).testTag("slot")) })
                    }
                }
            }
            val list = onNodeWithTag("series.seasons").getUnclippedBoundsInRoot()
            val slot = onNodeWithTag("slot").getUnclippedBoundsInRoot()
            assertTrue(slot.top >= list.bottom, "$width: the download (${slot.top}) is below the seasons (${list.bottom})")
            assertEquals(list.left.value, slot.left.value, 0.5f, "$width: both start at the same edge")
            assertEquals((width - 2 * gutter).toFloat(), (list.right - list.left).value, 0.5f, "$width: the seasons' width")
        }
    }

    @Test
    fun onAPhoneAnIconOnlyControlSitsOnTheTitleRow() = runComposeUiTest {
        for (entity in listOf(null, downloadRow("e1", DownloadState.Done, done = 1000))) {
            runComposeUiTest {
                phoneRowWith(entity)
                val title = onNodeWithText("A Fairly Long Episode Title Here", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
                val runtime = onNodeWithText(formatRuntime(200_000_000)!!, useUnmergedTree = true).getUnclippedBoundsInRoot()
                val control = onNodeWithTag("download.e1", useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertTrue(control.top < runtime.top, "${entity?.state}: the control (${control.top}) is below the runtime line (${runtime.top})")
                assertTrue(control.top < title.bottom, "${entity?.state}: the control is below the title")
            }
        }
    }

    @Test
    fun aSwipeDownRefreshesInPlace() = runComposeUiTest {
        var answer = CompletableDeferred("Old show")
        val model = SeriesDetailsModel(
            object : SeriesSource {
                override suspend fun item(id: String) = series(id, answer.await())
                override suspend fun seasons(seriesId: String) = seasons
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
                    ItemsResult(listOf(episode("e1", name = "Of ${answer.await()}")), 1, startIndex)
            },
            "s1",
        )
        setContent { JellyfinTheme { SeriesDetailsScreen(model, { null }, { null }, { null }, {}, {}) } }
        waitUntil { onAllNodes(hasTestTag("episode.e1")).fetchSemanticsNodes().isNotEmpty() }
        answer = CompletableDeferred()
        onNodeWithTag("screen.series").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }
        waitUntil { onAllNodes(hasTestTag("refresh.running")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("details.title").assertTextContains("Old show")
        onNodeWithTag("episode.e1").assertExists()
        answer.complete("New show")
        waitUntil { onAllNodes(hasTestTag("refresh.idle")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("details.title").assertTextContains("New show")
        onNodeWithText("Of New show", substring = true).assertExists()
    }

    @Test
    fun newEpisodeDataKeepsTheScrollPosition() = runComposeUiTest {
        fun season(name: String) = data.copy(episodes = Loadable.Ready((1..60).map { episode("e$it", number = it, name = "$name $it") }))
        var shown by mutableStateOf(season("Saved"))
        setContent { JellyfinTheme { SeriesDetailsContent(shown, { null }, {}, {}) } }
        onNodeWithTag("screen.series").performScrollToIndex(30)
        val row = onNodeWithTag("episode.e30").fetchSemanticsNode().boundsInRoot
        shown = season("New")
        waitForIdle()
        onNodeWithText("New 30", substring = true).assertExists()
        assertEquals(row, onNodeWithTag("episode.e30").fetchSemanticsNode().boundsInRoot)
    }
}

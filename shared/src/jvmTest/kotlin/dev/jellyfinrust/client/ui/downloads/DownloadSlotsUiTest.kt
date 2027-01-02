package dev.jellyfinrust.client.ui.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.details.SeriesData
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DownloadSlotsUiTest {
    private val controls = FakeControls()
    private val actions = DownloadActions(controls, CoroutineScope(Dispatchers.Unconfined))
    private val seasons = listOf(
        BaseItemDto(id = "season-1", name = "Season 1", type = "Season"),
        BaseItemDto(id = "season-2", name = "Season 2", type = "Season"),
    )
    private val data = SeriesData(series("s1", "Test Show"), seasons, "season-1", Loadable.Ready(listOf(episode("e1"), episode("e2", number = 2))))

    private fun ep(id: String, season: String, state: DownloadState = DownloadState.Done) =
        downloadRow(id, state, kind = "Episode", seriesId = "s1", seasonId = season)

    @Test
    fun itemSlotShowsTheItemsDownload() = runComposeUiTest {
        setContent { JellyfinTheme { ItemDownloadSlot(movie("m1"), mapOf("m1" to downloadRow("m1", DownloadState.Done)), actions) } }
        onNodeWithText("Downloaded").assertExists()
        onNodeWithTag("download.m1.delete").performClick()
        assertEquals(listOf("delete m1"), controls.calls)
    }

    @Test
    fun itemSlotCancelsWhatIsNotFinished() = runComposeUiTest {
        var row by mutableStateOf(downloadRow("m1", DownloadState.Queued))
        setContent { JellyfinTheme { ItemDownloadSlot(movie("m1"), mapOf("m1" to row), actions) } }
        val unfinished = listOf(DownloadState.Queued, DownloadState.Downloading, DownloadState.Paused, DownloadState.Failed)
        for (state in unfinished) {
            row = downloadRow("m1", state)
            waitForIdle()
            onNodeWithTag("download.m1.cancel").performClick()
        }
        assertEquals(unfinished.map { "cancel m1" }, controls.calls)
    }

    @Test
    fun itemSlotDownloads() = runComposeUiTest {
        setContent { JellyfinTheme { ItemDownloadSlot(movie("m1"), emptyMap(), actions) } }
        onNodeWithTag("download.m1.start").performClick()
        assertEquals(listOf("item m1"), controls.calls)
    }

    @Test
    fun downloadPosterIdsIncludesFinishedItemsSeriesAndSeasonsOnly() {
        val rows = listOf(
            downloadRow("m1", DownloadState.Done),
            downloadRow("m2", DownloadState.Downloading),
            ep("e1", "season-1", DownloadState.Done),
            ep("e2", "season-2", DownloadState.Paused),
        )
        assertEquals(setOf("m1", "e1", "s1", "season-1"), downloadPosterIds(rows))
        assertEquals(setOf("m1", "e1", "s1"), downloadedIds(rows))
    }

    @Test
    fun seasonSlotCountsTheSelectedSeason() = runComposeUiTest {
        val rows = listOf(ep("e1", "season-1"), ep("e3", "season-2"))
        setContent { JellyfinTheme { SeasonDownloadSlot(data, rows, actions) { _, _ -> setOf("e1", "e2") } } }
        waitUntil { onAllNodes(androidx.compose.ui.test.hasText("1/2 downloaded")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("download.season.start").assertTextContains("Download season").performClick()
        assertEquals(listOf("season s1 season-1"), controls.calls)
    }

    @Test
    fun completeSeasonDeletesItsEpisodes() = runComposeUiTest {
        val rows = listOf(ep("e1", "season-1"), ep("e2", "season-1"), ep("e3", "season-2"))
        setContent { JellyfinTheme { SeasonDownloadSlot(data, rows, actions) { _, _ -> setOf("e1", "e2") } } }
        waitUntil { onAllNodes(androidx.compose.ui.test.hasTestTag("download.season.delete")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("download.season.delete").performClick()
        assertEquals(listOf("deleteItems e1 e2"), controls.calls)
    }

    @Test
    fun seasonCountsOnlyEpisodesWithAFile() = runComposeUiTest {
        // Three episodes listed, one of them missing: the server counts two with a file.
        val listed = data.copy(episodes = Loadable.Ready(listOf(episode("e1"), episode("e2", number = 2), episode("e4", number = 3))))
        val asked = mutableListOf<Pair<String, String>>()
        val rows = listOf(ep("e1", "season-1"), ep("e2", "season-1"))
        setContent { JellyfinTheme { SeasonDownloadSlot(listed, rows, actions) { series, season -> asked += series to season; setOf("e1", "e2") } } }

        waitUntil { onAllNodes(androidx.compose.ui.test.hasTestTag("download.season.delete")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("s1" to "season-1"), asked)
    }

    @Test
    fun seasonCountsTheSpecialsListedInIt() = runComposeUiTest {
        // The server lists a special (in the Specials season) within season 1; Download season queued it too.
        val rows = listOf(ep("e1", "season-1"), ep("e2", "season-1"), ep("sp1", "season-specials"), ep("e3", "season-2"))
        setContent { JellyfinTheme { SeasonDownloadSlot(data, rows, actions) { _, _ -> setOf("e1", "e2", "sp1") } } }

        waitUntil { onAllNodes(androidx.compose.ui.test.hasTestTag("download.season.delete")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("download.season.delete").performClick()
        assertEquals(listOf("deleteItems e1 e2 sp1"), controls.calls)
    }

    @Test
    fun seasonWithoutACountNeverLooksComplete() = runComposeUiTest {
        val rows = listOf(ep("e1", "season-1"), ep("e2", "season-1"))
        setContent { JellyfinTheme { SeasonDownloadSlot(data, rows, actions) { _, _ -> kotlinx.coroutines.awaitCancellation() } } }
        onNodeWithTag("download.season.start").assertExists()
    }

    @Test
    fun seriesSlotUsesTheServersEpisodeCount() = runComposeUiTest {
        val rows = listOf(ep("e1", "season-1"), ep("e2", "season-1"))
        setContent { JellyfinTheme { SeriesDownloadSlot(data, rows, actions) { 3 } } }
        waitUntil { onAllNodes(androidx.compose.ui.test.hasText("2/3 downloaded")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("download.series.start").assertTextContains("Download series").performClick()
        assertEquals(listOf("series s1"), controls.calls)
    }

    @Test
    fun completeSeriesDeletesIt() = runComposeUiTest {
        val rows = listOf(ep("e1", "season-1"), ep("e2", "season-1"), ep("e3", "season-2"))
        setContent { JellyfinTheme { SeriesDownloadSlot(data, rows, actions) { 3 } } }
        waitUntil { onAllNodes(androidx.compose.ui.test.hasTestTag("download.series.delete")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("download.series.delete").performClick()
        assertEquals(listOf("deleteSeries s1"), controls.calls)
    }

    @Test
    fun aFailedCountNeverLooksComplete() = runComposeUiTest {
        val rows = listOf(ep("e1", "season-1")) // one episode downloaded from its row
        setContent { JellyfinTheme { SeriesDownloadSlot(data, rows, actions) { error("server error") } } }
        waitForIdle()
        onNodeWithTag("download.series.start").assertExists()
        onNodeWithTag("download.series.delete").assertDoesNotExist()
        onNodeWithText("1/1 downloaded").assertExists()
    }

    @Test
    fun seriesSlotWithoutACountStillOffersDownload() = runComposeUiTest {
        setContent { JellyfinTheme { SeriesDownloadSlot(data, emptyList(), actions) { error("offline") } } }
        onNodeWithTag("download.series.start").performClick()
        assertEquals(listOf("series s1"), controls.calls)
    }

    @Test
    fun theErrorMessageKeepsClearOfTheBottomAndSideInsets() = runComposeUiTest {
        controls.fail = RuntimeException("no room")
        setContent {
            JellyfinTheme {
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.jellyfinrust.client.ui.components.LocalContentInsets provides androidx.compose.foundation.layout.PaddingValues(start = 40.dp, top = 30.dp, end = 30.dp, bottom = 48.dp),
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.size(400.dp, 700.dp)) { DownloadErrors(actions, Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) }
                }
            }
        }
        waitForIdle()
        actions.download("x")
        waitUntil { onAllNodes(hasText("Couldn't start the download", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val bar = onNodeWithText("Couldn't start the download", substring = true).getUnclippedBoundsInRoot()
        assertTrue(bar.bottom <= 700.dp - 48.dp, "the message ends at ${bar.bottom}, under the navigation bar")
        assertTrue(bar.left >= 40.dp && bar.right <= 400.dp - 30.dp, "the message spans ${bar.left} to ${bar.right}")
    }

    @Test
    fun theCountsAreAskedForWithEachLoadFromTheServerAndNotForTheSavedCopy() = runComposeUiTest {
        val rows = listOf(ep("e1", "season-1"))
        var onServer = setOf("e1")
        var asked = 0
        var shown by mutableStateOf(data.copy(serverLoads = 0))
        setContent {
            JellyfinTheme {
                Column {
                    SeasonDownloadSlot(shown, rows, actions) { _, _ -> asked++; onServer }
                    SeriesDownloadSlot(shown, rows, actions) { asked++; onServer.size }
                }
            }
        }
        waitForIdle()
        assertEquals(0, asked)
        shown = data.copy(serverLoads = 1)
        waitForIdle()
        onNodeWithTag("download.season.delete").assertExists()
        onNodeWithTag("download.series.delete").assertExists()
        onServer = setOf("e1", "e2") // a new episode
        shown = data.copy(serverLoads = 2)
        waitForIdle()
        onNodeWithTag("download.season.start").assertExists()
        onNodeWithTag("download.series.start").assertExists()
    }
}

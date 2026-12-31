package dev.jellyfinrust.client.ui.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import kotlin.test.assertTrue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DownloadsScreenUiTest {
    private val calls = mutableListOf<String>()
    private val showState = DownloadsState(
        series = listOf(
            SeriesGroup(
                container("s1", "Series", "Test Show"),
                listOf(
                    SeasonGroup(container("s1-season-1", "Season", "Season 1", "s1", 1), listOf(episodeRow("e1", "s1", 1, 1, title = "Pilot"), episodeRow("e2", "s1", 1, 2))),
                    SeasonGroup(container("s1-season-2", "Season", "Season 2", "s1", 2), listOf(episodeRow("e3", "s1", 2, 1))),
                ),
            ),
        ),
    )

    private fun ComposeUiTest.show(state: DownloadsState, width: Int = 1000) = setContent {
        var expanded by remember { mutableStateOf(emptySet<String>()) }
        JellyfinTheme {
            Box(Modifier.size(width.dp, 800.dp)) { DownloadsContent(
                state, poster = { null }, expanded = expanded, onToggleSeries = { expanded = if (it in expanded) expanded - it else expanded + it },
                onPlay = { calls += "play $it" }, onPause = { calls += "pause $it" }, onResume = { calls += "resume $it" },
                onCancel = { calls += "cancel $it" }, onDelete = { calls += "delete $it" }, onDeleteAll = { calls += "deleteAll ${it.joinToString(",")}" },
            ) }
        }
    }

    @Test
    fun emptyState() = runComposeUiTest {
        show(DownloadsState())
        onNodeWithText("Nothing downloaded yet. Use Download on a movie or series.").assertExists()
    }

    @Test
    fun expandSeriesShowsEpisodes() = runComposeUiTest {
        show(showState)
        onNodeWithText("3 episodes").assertExists()
        onNodeWithTag("downloads.episode.e1").assertDoesNotExist()

        onNodeWithTag("downloads.series.s1").performClick()

        onNodeWithText("Season 1").assertExists()
        onNodeWithText("Season 2").assertExists()
        onNodeWithTag("downloads.episode.e1").assertExists()
        onNodeWithText("E1 · Pilot").assertExists()
        onNodeWithTag("downloads.episode.e3").performClick()
        assertEquals(listOf("play e3"), calls)

        onNodeWithTag("downloads.series.s1").performClick()
        onNodeWithTag("downloads.episode.e1").assertDoesNotExist()
    }

    @Test
    fun onAPhoneAnEpisodeKeepsRoomForItsTitle() = runComposeUiTest {
        val long = DownloadsState(series = listOf(SeriesGroup(container("s1", "Series", "Test Show"), listOf(SeasonGroup(container("s1-season-1", "Season", "Season 1", "s1", 1), listOf(episodeRow("e1", "s1", 1, 1, title = "An Episode With A Rather Long Title")))))))
        show(long, width = 400)
        onNodeWithTag("downloads.series.s1").performClick()
        val title = onNodeWithText("An Episode With A Rather Long Title", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(title.width >= 150.dp, "the episode title is ${title.width} wide")
    }

    @Test
    fun aTabletInPortraitKeepsTheEpisodeIndent() = runComposeUiTest {
        val long = DownloadsState(series = listOf(SeriesGroup(container("s1", "Series", "Test Show"), listOf(SeasonGroup(container("s1-season-1", "Season", "Season 1", "s1", 1), listOf(episodeRow("e1", "s1", 1, 1, title = "An Episode With A Rather Long Title")))))))
        show(long, width = 580)
        onNodeWithTag("downloads.series.s1").performClick()
        val title = onNodeWithText("An Episode With A Rather Long Title", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(title.left >= 24.dp + 72.dp + 96.dp, "the episode is indented only to ${title.left}")
    }

    @Test
    fun seasonsWithoutTheirOwnRowsStillExpand() = runComposeUiTest {
        val noSeasonId = episodeRow("e8", "s1", 0, 4, title = "Special").copy(seasonId = null)
        val seasonRowMissing = episodeRow("e7", "s1", 3, 1, title = "Third")
        show(
            DownloadsState(
                series = listOf(
                    SeriesGroup(
                        container("s1", "Series", "Test Show"),
                        listOf(SeasonGroup(null, listOf(noSeasonId)), SeasonGroup(null, listOf(seasonRowMissing))),
                    ),
                ),
            ),
        )

        onNodeWithTag("downloads.series.s1").performClick()

        onNodeWithTag("downloads.episode.e8").assertExists()
        onNodeWithTag("downloads.episode.e7").assertExists()
        onNodeWithText("Episodes").assertExists()
        onNodeWithText("Season 3").assertExists()
    }

    @Test
    fun deletingAShowDeletesOnlyTheEpisodesItLists() = runComposeUiTest {
        // e4 of the same show is paused at 90% under In progress: the show's delete must leave it.
        show(showState.copy(active = listOf(episodeRow("e4", "s1", 2, 2, DownloadState.Paused))))
        onNodeWithTag("downloads.series.s1.delete").performClick()
        assertEquals(listOf("deleteAll e1,e2,e3"), calls)
    }

    @Test
    fun deleteEpisodeCallsBack() = runComposeUiTest {
        show(showState)
        onNodeWithTag("downloads.series.s1").performClick()
        onNodeWithTag("download.e2.delete").performClick()
        assertEquals(listOf("delete e2"), calls)
    }

    @Test
    fun moviePlaysAndDeletes() = runComposeUiTest {
        show(DownloadsState(movies = listOf(downloadRow("m1", DownloadState.Done, done = 19_675_354, total = 19_675_354, title = "Test Movie"))))
        onNodeWithText("Movies").assertExists()
        onNodeWithText("19.7 MB").assertExists()
        onNodeWithTag("downloads.movie.m1").performClick()
        onNodeWithTag("download.m1.delete").performClick()
        assertEquals(listOf("play m1", "delete m1"), calls)
    }

    @Test
    fun aQueuedDownloadSaysWhatItWaitsFor() = runComposeUiTest {
        show(DownloadsState(active = listOf(downloadRow("m1", DownloadState.Queued, error = "Waiting for the server"))))
        onNodeWithText("Waiting for the server").assertExists()
    }

    @Test
    fun inProgressShowsProgressAndActions() = runComposeUiTest {
        show(
            DownloadsState(
                active = listOf(
                    downloadRow("m1", DownloadState.Downloading, done = 450, title = "Test Movie"),
                    downloadRow("m2", DownloadState.Paused, done = 100, title = "Other"),
                    episodeRow("e1", "s1", 1, 2, DownloadState.Failed).copy(error = "Network error", title = "Second"),
                ),
            ),
        )
        onNodeWithText("In progress").assertExists()
        onNodeWithText("45% · 450 B of 1.0 KB").assertExists()
        onNodeWithText("Paused · 10% · 100 B of 1.0 KB").assertExists()
        onNodeWithTag("downloads.active.m1.bar").assertExists()
        onNodeWithText("S1:E2 · Second").assertExists()
        onNodeWithText("Network error").assertExists()
        onNodeWithTag("download.m1.pause").performClick()
        onNodeWithTag("download.m2.resume").performClick()
        onNodeWithTag("download.e1.retry").performClick()
        onNodeWithTag("download.m1.cancel").performClick()
        assertEquals(listOf("pause m1", "resume m2", "resume e1", "cancel m1"), calls)
    }
}

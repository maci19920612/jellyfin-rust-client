package dev.jellyfinrust.client.ui.downloads

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.data.db.OfflineContainerEntity
import dev.jellyfinrust.client.download.DownloadsSource
import dev.jellyfinrust.client.download.StoredItem
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.ui.components.Loadable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

fun container(id: String, kind: String, title: String, seriesId: String? = null, sortKey: Long = 0) = OfflineContainerEntity(
    itemId = id, serverId = "srv1", userId = "u1", kind = kind, seriesId = seriesId, title = title, sortKey = sortKey,
    metadataJson = "{}", createdAt = 0,
)

fun episodeRow(id: String, seriesId: String, season: Int, number: Int, state: DownloadState = DownloadState.Done, title: String = "Episode $id") =
    downloadRow(
        id, state, kind = "Episode", seriesId = seriesId, seasonId = "$seriesId-season-$season", title = title,
        sortKey = season * 10_000L + number, done = if (state == DownloadState.Done) 1_000 else 0,
    )

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsModelTest {
    private val show = listOf(
        container("s1", "Series", "Test Show"),
        container("s1-season-1", "Season", "Season 1", "s1", 1),
        container("s1-season-2", "Season", "Season 2", "s1", 2),
        container("s2", "Series", "Another Show"),
        container("s2-season-1", "Season", "Season 1", "s2", 1),
    )

    @Test
    fun groupsSeriesAndSeasonsSorted() {
        val rows = listOf(
            episodeRow("e3", "s1", 2, 1),
            episodeRow("e2", "s1", 1, 2),
            episodeRow("e1", "s1", 1, 1),
            episodeRow("x1", "s2", 1, 1),
            downloadRow("m2", DownloadState.Done, title = "b movie"),
            downloadRow("m1", DownloadState.Done, title = "A movie"),
        )

        val state = groupDownloads(rows, show)

        assertEquals(listOf("A movie", "b movie"), state.movies.map { it.title })
        assertEquals(listOf("Another Show", "Test Show"), state.series.map { it.container.title })
        val testShow = state.series[1]
        assertEquals(listOf("Season 1", "Season 2"), testShow.seasons.map { it.container?.title })
        assertEquals(listOf(listOf("e1", "e2"), listOf("e3")), testShow.seasons.map { season -> season.episodes.map { it.itemId } })
        assertTrue(state.active.isEmpty())
    }

    @Test
    fun activeSectionHoldsQueuedDownloadingPausedFailed() {
        val rows = listOf(
            downloadRow("m1", DownloadState.Failed, error = "Network error", createdAt = 1),
            downloadRow("m2", DownloadState.Done, createdAt = 2),
            episodeRow("e2", "s1", 1, 2, DownloadState.Queued).copy(createdAt = 3),
            episodeRow("e1", "s1", 1, 1, DownloadState.Downloading).copy(createdAt = 3),
            downloadRow("m3", DownloadState.Paused, createdAt = 4),
        )

        val state = groupDownloads(rows, show)

        assertEquals(listOf("m1", "e1", "e2", "m3"), state.active.map { it.itemId })
        assertEquals(listOf("m2"), state.movies.map { it.itemId })
        assertTrue(state.series.isEmpty(), "a show with nothing finished isn't listed under Shows yet")
    }

    @Test
    fun missingContainerFallsBackToTheEpisodeMetadata() {
        val stored = StoredItem(episode("e1", seriesId = "s9").copy(seriesName = "Lost Show"), "e1", emptyList())
        val row = episodeRow("e1", "s9", 1, 1).copy(metadataJson = ApiJson.encodeToString(StoredItem.serializer(), stored))

        val state = groupDownloads(listOf(row), emptyList())

        assertEquals("Lost Show", state.series.single().container.title)
        assertEquals(null, state.series.single().seasons.single().container)
    }

    @Test
    fun episodeWithoutASeriesStandsAlone() {
        val orphan = episodeRow("e9", "s9", 1, 3).copy(seriesId = null, seasonId = null, title = "Lost Episode")

        val state = groupDownloads(listOf(orphan), show)

        assertTrue(state.series.isEmpty(), "no show with an empty id, which can't be deleted")
        assertEquals(listOf("e9"), state.movies.map { it.itemId })
    }

    @Test
    fun emptyWhenNothingIsDownloaded() {
        assertTrue(groupDownloads(emptyList(), show).isEmpty)
    }

    @Test
    fun modelFollowsTheSourceAndFindsLocalPosters() = runTest {
        val rows = MutableStateFlow<List<DownloadEntity>>(emptyList())
        val containers = MutableStateFlow(show)
        val looked = mutableListOf<String>()
        val source = object : DownloadsSource {
            override fun downloads() = rows
            override fun containers() = containers
            override fun localImage(itemId: String): String? {
                looked += itemId
                return if (itemId != "e2") "/images/$itemId.jpg" else null
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val model = DownloadsModel(source, dispatcher, dispatcher)
        assertIs<Loadable.Loading>(model.state.value)

        runCurrent()
        assertTrue(assertIs<Loadable.Ready<DownloadsState>>(model.state.value).value.isEmpty)

        rows.value = listOf(episodeRow("e1", "s1", 1, 1), episodeRow("e2", "s1", 1, 2), downloadRow("m1", DownloadState.Downloading))
        runCurrent()
        val state = assertIs<Loadable.Ready<DownloadsState>>(model.state.value).value
        assertEquals(listOf("m1"), state.active.map { it.itemId })
        assertEquals(mapOf("e1" to "/images/e1.jpg", "s1" to "/images/s1.jpg", "s1-season-1" to "/images/s1-season-1.jpg"), state.posters)
        assertTrue("m1" !in looked, "nothing to look for until a download is done")

        // Progress ticks don't look at the disk again for what is already known.
        looked.clear()
        rows.value = listOf(episodeRow("e1", "s1", 1, 1), episodeRow("e2", "s1", 1, 2), downloadRow("m1", DownloadState.Downloading, done = 500))
        runCurrent()
        assertTrue(looked.isEmpty(), "looked again at $looked")
        model.dispose()
    }

    @Test
    fun aSharedPosterMissingAtFirstShowsOnceAnotherEpisodeSavesIt() = runTest {
        val saved = mutableMapOf("e1" to "/images/e1.jpg") // e1's try at the show's poster failed
        val rows = MutableStateFlow(listOf(episodeRow("e1", "s1", 1, 1), episodeRow("e2", "s1", 1, 2, state = DownloadState.Downloading)))
        val source = object : DownloadsSource {
            override fun downloads() = rows
            override fun containers() = MutableStateFlow(show)
            override fun localImage(itemId: String): String? = saved[itemId]
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val model = DownloadsModel(source, dispatcher, dispatcher)
        runCurrent()
        assertTrue("s1" !in assertIs<Loadable.Ready<DownloadsState>>(model.state.value).value.posters)

        // e2's download saves the show's poster, then is done.
        saved["s1"] = "/images/s1.jpg"
        saved["e2"] = "/images/e2.jpg"
        rows.value = listOf(episodeRow("e1", "s1", 1, 1), episodeRow("e2", "s1", 1, 2))
        runCurrent()

        assertEquals("/images/s1.jpg", assertIs<Loadable.Ready<DownloadsState>>(model.state.value).value.posters["s1"])
        model.dispose()
    }

    @Test
    fun toggleExpandsAndCollapsesSeries() = runTest {
        val source = object : DownloadsSource {
            override fun downloads() = MutableStateFlow(emptyList<DownloadEntity>())
            override fun containers() = MutableStateFlow(emptyList<OfflineContainerEntity>())
            override fun localImage(itemId: String): String? = null
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val model = DownloadsModel(source, dispatcher, dispatcher)

        model.toggleSeries("s1")
        assertEquals(setOf("s1"), model.expanded.value)
        model.toggleSeries("s1")
        assertEquals(emptySet(), model.expanded.value)
        model.dispose()
    }
}

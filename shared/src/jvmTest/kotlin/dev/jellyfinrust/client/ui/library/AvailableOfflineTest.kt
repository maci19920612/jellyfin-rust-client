package dev.jellyfinrust.client.ui.library

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.data.SavedPageSource
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.data.db.OfflineContainerEntity
import dev.jellyfinrust.client.download.DownloadsSource
import dev.jellyfinrust.client.download.StoredItem
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class AvailableOfflineTest {
    private val connection = MutableStateFlow(ConnectionState.Offline)
    private val rows = MutableStateFlow(emptyList<DownloadEntity>())
    private val containers = MutableStateFlow(emptyList<OfflineContainerEntity>())
    private val libraries = MutableStateFlow(listOf(library("l1", "Movies", "movies"), library("l2", "Shows", "tvshows")))
    private val downloads = object : DownloadsSource {
        override fun downloads() = rows
        override fun containers() = containers
        override fun localImage(itemId: String): String? = null
    }
    private var savedItems = (0 until 220).map { movie("m$it") }
    private var savedCount = Int.MAX_VALUE
    private val starts = mutableListOf<Int>()
    private var elsewhere = emptyList<BaseItemDto>() // what the other movie library, l3, has saved
    private val saved = SavedPageSource { library, _, start, limit ->
        if (library == "l3") return@SavedPageSource ItemsResult(elsewhere.drop(start).take(limit), elsewhere.size, start)
        starts += start
        if (start >= savedCount) null else ItemsResult(savedItems.drop(start).take(limit), savedItems.size, start)
    }
    private val lists = mutableListOf<List<BaseItemDto>>()
    private val shown get() = lists.last().map { it.id }

    private fun TestScope.collect(collectionType: String = "movies") {
        val flow = availableOffline(if (collectionType == "movies") "l1" else "l2", collectionType, connection, downloads, libraries, saved, StandardTestDispatcher(testScheduler))
        backgroundScope.launch { flow.collect { lists += it } }
        runCurrent()
    }

    private fun done(vararg ids: String) = ids.map { downloadRow(it, DownloadState.Done) }

    @Test
    fun downloadsOnPagesTheGridHasNotLoadedAreFoundInTheLibrarysOrder() = runTest {
        rows.value = done("m130", "m3")
        collect()
        assertEquals(listOf("m3", "m130"), shown)
        assertEquals(listOf(0, 50, 100), starts) // no further than the last one
    }

    @Test
    fun onlyFinishedDownloadsCount() = runTest {
        rows.value = done("m3") + downloadRow("m4", DownloadState.Downloading) + downloadRow("m5", DownloadState.Paused)
        collect()
        assertEquals(listOf("m3"), shown)
    }

    @Test
    fun nothingDownloadedReadsNothing() = runTest {
        collect()
        assertEquals(emptyList(), shown)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun aSeriesIsAvailableWithOneDownloadedEpisode() = runTest {
        savedItems = (0 until 5).map { series("s$it") }
        rows.value = done("m3") + listOf("e1", "e2").map { downloadRow(it, DownloadState.Done, kind = "Episode", seriesId = "s2") } +
            downloadRow("e9", DownloadState.Queued, kind = "Episode", seriesId = "s4")
        collect("tvshows")
        assertEquals(listOf("s2"), shown)
    }

    @Test
    fun followsTheConnectionAndIsEmptyUnlessOffline() = runTest {
        rows.value = done("m3")
        connection.value = ConnectionState.Unknown
        collect()
        assertEquals(emptyList(), shown)
        connection.value = ConnectionState.Online
        runCurrent()
        assertEquals(emptyList(), shown)
        assertEquals(emptyList(), starts)
        connection.value = ConnectionState.Offline
        runCurrent()
        assertEquals(listOf("m3"), shown)
        connection.value = ConnectionState.Online
        runCurrent()
        assertEquals(emptyList(), shown)
    }

    @Test
    fun aDownloadDeletedWhileOfflineLeaves() = runTest {
        rows.value = done("m3", "m60")
        collect()
        rows.value = done("m60")
        runCurrent()
        assertEquals(listOf("m60"), shown)
    }

    @Test
    fun aDownloadsProgressReadsNothingAgain() = runTest {
        rows.value = done("m3") + downloadRow("m4", DownloadState.Downloading, done = 1)
        collect()
        starts.clear()
        rows.value = done("m3") + downloadRow("m4", DownloadState.Downloading, done = 2)
        runCurrent()
        assertEquals(emptyList(), starts)
    }

    @Test
    fun aDownloadOnNoSavedPageComesLastFromItsOwnCopy() = runTest {
        savedCount = 50 // the later pages were never saved
        val stored = ApiJson.encodeToString(StoredItem.serializer(), StoredItem(movie("new", "Newly added", year = 2024), "new", emptyList()))
        rows.value = listOf(downloadRow("new", DownloadState.Done, title = "Newly added").copy(metadataJson = stored), downloadRow("odd", DownloadState.Done, title = "A title only")) + done("m3")
        collect()
        assertEquals(listOf("m3", "odd", "new"), shown) // by title after the found ones
        assertEquals(2024, lists.last().last().productionYear)
        assertEquals("A title only", lists.last()[1].name)
    }

    @Test
    fun aSeriesOnNoSavedPageComesFromItsStoredCopy() = runTest {
        savedItems = listOf(series("s1"))
        rows.value = listOf(downloadRow("e1", DownloadState.Done, kind = "Episode", seriesId = "s9", seasonId = "se1"))
        containers.value = listOf(
            OfflineContainerEntity("s9", "srv1", "u1", "Series", null, "New show", 0, ApiJson.encodeToString(BaseItemDto.serializer(), series("s9", "New show")), 0),
        )
        collect("tvshows")
        assertEquals(listOf(series("s9", "New show")), lists.last())
    }

    @Test
    fun aDownloadFromAnotherLibraryOfTheKindIsNotListed() = runTest {
        libraries.value += library("l3", "More movies", "movies")
        elsewhere = listOf(movie("x1"))
        rows.value = done("m3", "x1")
        collect()
        assertEquals(listOf("m3"), shown)
        assertEquals(listOf(0, 50, 100, 150, 200), starts) // looked through once, then it ends
    }

    @Test
    fun aDownloadOnNoLibrarysSavedPagesIsNotLost() = runTest {
        libraries.value += library("l3", "More movies", "movies")
        elsewhere = listOf(movie("x1"))
        savedItems = savedItems.filter { it.id != "m49" } // pushed off the first page, saved again since the second
        rows.value = done("m3", "m49", "x1")
        collect()
        assertEquals(listOf("m3", "m49"), shown)
    }

    @Test
    fun untilTheLibrariesAreKnownOnlyWhatIsOnThisOnesPagesIsListed() = runTest {
        val known = libraries.value
        libraries.value = emptyList()
        rows.value = done("m3", "new")
        collect()
        assertEquals(listOf("m3"), shown)
        libraries.value = known
        runCurrent()
        assertEquals(listOf("m3", "new"), shown)
    }
}

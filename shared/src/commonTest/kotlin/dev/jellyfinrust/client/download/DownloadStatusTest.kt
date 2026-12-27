package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.ActiveDownload
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DownloadStatusTest {
    private fun row(id: String, state: DownloadState, done: Long = 0, total: Long = 1_000, error: String? = null, createdAt: Long = 0, sortKey: Long = 0, series: String? = null) =
        DownloadEntity(
            itemId = id, serverId = "srv", userId = "u", kind = if (series == null) "Movie" else "Episode", seriesId = series, seasonId = null,
            title = "Title $id", sortKey = sortKey,
            metadataJson = ApiJson.encodeToString(StoredItem.serializer(), StoredItem(BaseItemDto(id = id, name = id, seriesName = series), null, emptyList())),
            mediaSourceId = id, container = "mkv", expectedBytes = total, downloadedBytes = done, state = state, error = error, createdAt = createdAt,
        )

    private fun active(id: String, state: DownloadState, done: Long = 0, total: Long = 1_000, error: String? = null, createdAt: Long = 0, sortKey: Long = 0, series: String? = null) =
        ActiveDownload(id, if (series == null) "Movie" else "Episode", "Title $id", series, sortKey, total, done, state, error, createdAt)

    @Test
    fun nothingToDoIsNoStatus() {
        val rows = emptyList<ActiveDownload>()
        assertNull(downloadStatus(rows, requesting = false))
        // From the press of the button on, before the server has said what there is to download.
        assertEquals(DownloadStatus(null, "Downloads"), downloadStatus(rows, requesting = true))
        assertEquals("Starting", downloadStatus(rows, requesting = true)?.text)
    }

    @Test
    fun theRunningDownloadIsShownWithWhatWaitsBehindIt() {
        val rows = listOf(
            active("e2", DownloadState.Queued, sortKey = 10_002, series = "Show"),
            active("e1", DownloadState.Downloading, done = 455, sortKey = 10_001, series = "Show"),
            active("m", DownloadState.Queued, createdAt = 5),
        )
        val status = downloadStatus(rows, requesting = false)!!
        assertEquals("e1", status.itemId)
        assertEquals("S1:E1 · Title e1", status.title)
        assertEquals("45% · 2 more waiting · Show", status.text)
    }

    @Test
    fun betweenTwoDownloadsTheNextOneIsShown() {
        val rows = listOf(active("b", DownloadState.Queued, createdAt = 2), active("a", DownloadState.Queued, createdAt = 1))
        val status = downloadStatus(rows, requesting = false)!!
        assertEquals("Title a", status.title)
        assertEquals("Starting · 1 more waiting", status.text)
    }

    @Test
    fun aServerThatIsAwayIsSaid() {
        // Its row is queued again meanwhile, and may not be the first one.
        val rows = listOf(active("a", DownloadState.Queued, createdAt = 1), active("b", DownloadState.Queued, done = 500, createdAt = 2, error = DownloadManager.WAITING_FOR_SERVER))
        val status = downloadStatus(rows, requesting = false)!!
        assertEquals("b", status.itemId)
        assertEquals(true, status.waitingForServer)
        assertEquals("Waiting for the server · 1 more waiting", status.text)
    }

    @Test
    fun anUnknownSizeHasNoPercent() {
        assertNull(downloadStatus(listOf(active("a", DownloadState.Downloading, done = 10, total = 0)), requesting = false)?.percent)
    }

    @Test
    fun onlyTheLastEndedDownloadsStayAndFailuresLongest() {
        val shown = listOf(ShownEnded("a", false, 3), ShownEnded("b", true, 1), ShownEnded("c", false, 2))
        assertEquals(emptyList(), endedToDrop(shown, keep = 4))
        assertEquals(listOf("c"), endedToDrop(shown, keep = 3))
        assertEquals(listOf("c", "a", "b"), endedToDrop(shown, keep = 1))
        assertEquals(1, endedToDrop((1..8).map { ShownEnded("$it", false, it.toLong()) }).size)
    }

    @Test
    fun theEndSaysWhatItWasAndWhyItFailed() {
        val episode = row("e1", DownloadState.Done, sortKey = 20_003, series = "Show")
        assertEquals("Downloaded", downloadEnded(episode, null).headline)
        assertEquals("S2:E3 · Title e1 · Show", downloadEnded(episode, null).text)
        val movie = downloadEnded(row("m", DownloadState.Failed), "Not enough space")
        assertEquals("Download failed", movie.headline)
        assertEquals("Title m\nNot enough space", movie.text)
    }
}

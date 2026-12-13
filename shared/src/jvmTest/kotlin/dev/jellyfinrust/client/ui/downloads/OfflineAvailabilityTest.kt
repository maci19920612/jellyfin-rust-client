package dev.jellyfinrust.client.ui.downloads

import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OfflineAvailabilityTest {
    private val rows = listOf(
        downloadRow("m1", DownloadState.Done),
        downloadRow("e1", DownloadState.Done, kind = "Episode", seriesId = "s1"),
        downloadRow("m2", DownloadState.Downloading),
    )
    private val downloaded = downloadedIds(rows)

    @Test
    fun onlineEverythingOpens() {
        assertTrue(canOpen(movie("m9"), offline = false, downloaded))
    }

    @Test
    fun offlineOnlyWhatIsDownloadedOpens() {
        assertTrue(canOpen(movie("m1"), offline = true, downloaded))
        assertTrue(canOpen(episode("e1", "s1"), offline = true, downloaded))
        assertFalse(canOpen(movie("m2"), offline = true, downloaded), "still downloading")
        assertFalse(canOpen(episode("e2", "s1"), offline = true, downloaded))
    }

    @Test
    fun offlineAShowOpensWhenOneOfItsEpisodesIsDownloaded() {
        assertTrue(canOpen(series("s1"), offline = true, downloaded))
        assertFalse(canOpen(series("s2"), offline = true, downloaded))
    }
}

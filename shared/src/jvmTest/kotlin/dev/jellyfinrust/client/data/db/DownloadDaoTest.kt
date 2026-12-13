package dev.jellyfinrust.client.data.db

import dev.jellyfinrust.client.testing.inMemoryDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DownloadDaoTest {
    private val dao = inMemoryDb().downloadDao()

    private fun row(server: String, user: String, item: String) = DownloadEntity(
        itemId = item, serverId = server, userId = user, kind = "Movie", seriesId = null, seasonId = null, title = item,
        sortKey = 0, metadataJson = "{}", mediaSourceId = null, container = "mkv", expectedBytes = 1, downloadedBytes = 0,
        state = DownloadState.Queued, error = null, createdAt = 1,
    )

    @Test
    fun twoUsersCanDownloadTheSameItem() = runTest {
        dao.upsert(row("srv1", "alice", "m1"))
        dao.upsert(row("srv1", "bob", "m1"))

        assertNotNull(dao.get("srv1", "alice", "m1"))
        assertNotNull(dao.get("srv1", "bob", "m1"))
        assertEquals(listOf("m1"), dao.observeForUser("srv1", "alice").first().map { it.itemId })
        dao.delete("srv1", "bob", "m1")
        assertNotNull(dao.get("srv1", "alice", "m1"))
    }

    @Test
    fun nextQueuedIsPerUser() = runTest {
        dao.upsert(row("srv1", "alice", "m1"))
        assertEquals(null, dao.nextQueued("srv1", "bob"))
        assertEquals("m1", dao.nextQueued("srv1", "alice")?.itemId)
    }
}

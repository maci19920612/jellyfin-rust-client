package dev.jellyfinrust.client.ui.downloads

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.download.DownloadControls
import dev.jellyfinrust.client.download.DownloadsNotDeleted
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

/** Records calls; [requestItem] fails when [fail] is set. */
class FakeControls : DownloadControls {
    val calls = mutableListOf<String>()
    var fail: Exception? = null
    var failDeleteOf = emptySet<String>()
    override suspend fun requestItem(itemId: String) {
        fail?.let { throw it }
        calls += "item $itemId"
    }
    override suspend fun requestSeason(seriesId: String, seasonId: String) { calls += "season $seriesId $seasonId" }
    override suspend fun requestSeries(seriesId: String) { calls += "series $seriesId" }
    override suspend fun pause(itemId: String) { calls += "pause $itemId" }
    override suspend fun resume(itemId: String) { calls += "resume $itemId" }
    override suspend fun cancel(itemId: String) { calls += "cancel $itemId" }
    override suspend fun delete(itemId: String) {
        calls += "delete $itemId"
        if (itemId in failDeleteOf) throw kotlinx.io.IOException("$itemId is in use")
    }
    /** Like the manager: one batch, past failures, reported once. */
    override suspend fun deleteItems(itemIds: List<String>) {
        calls += "deleteItems ${itemIds.joinToString(" ")}"
        val failed = itemIds.filter { it in failDeleteOf }
        if (failed.isNotEmpty()) throw DownloadsNotDeleted(failed.size, itemIds.size, IOException("${failed.first()} is in use"))
    }
    override suspend fun deleteSeries(seriesId: String) { calls += "deleteSeries $seriesId" }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadActionsTest {
    @Test
    fun forwardsEveryAction() = runTest {
        val controls = FakeControls()
        val actions = DownloadActions(controls, backgroundScope)

        actions.download("m1")
        actions.downloadSeason("s1", "season-1")
        actions.downloadSeries("s1")
        actions.pause("m1")
        actions.resume("m1")
        actions.cancel("m1")
        actions.delete("m1")
        actions.deleteAll(listOf("e1", "e2"))
        actions.deleteSeries("s1")
        runCurrent()

        assertEquals(
            listOf("item m1", "season s1 season-1", "series s1", "pause m1", "resume m1", "cancel m1", "delete m1", "deleteItems e1 e2", "deleteSeries s1"),
            controls.calls,
        )
    }

    @Test
    fun onlyAskingForADownloadIsTheMomentToAskAboutNotifications() = runTest {
        var asked = 0
        val actions = DownloadActions(FakeControls(), backgroundScope, onAsked = { asked++ })
        actions.pause("m1")
        actions.resume("m1")
        actions.delete("m1")
        assertEquals(0, asked)
        actions.download("m1")
        assertEquals(1, asked) // at once, while the press is still the reason
        actions.downloadSeason("s1", "season-1")
        actions.downloadSeries("s1")
        assertEquals(3, asked)
    }

    @Test
    fun deleteAllIsOneBatchReportedOnce() = runTest {
        val controls = FakeControls().apply { failDeleteOf = setOf("e1") }
        val actions = DownloadActions(controls, backgroundScope)
        val errors = mutableListOf<String>()
        backgroundScope.launch { actions.errors.collect { errors += it } }
        runCurrent()

        actions.deleteAll(listOf("e1", "e2", "e3"))
        runCurrent()

        assertEquals(listOf("deleteItems e1 e2 e3"), controls.calls)
        assertEquals(listOf("Couldn't delete 1 of 3 downloads: e1 is in use"), errors)
    }

    @Test
    fun aFailedRequestIsReported() = runTest {
        val controls = FakeControls().apply { fail = ApiException.Network(IOException("refused")) }
        val actions = DownloadActions(controls, backgroundScope)
        val error = async { actions.errors.first() }
        runCurrent()

        actions.download("m1")
        runCurrent()

        assertEquals("Couldn't start the download: Can't reach the server", error.await())
    }
}

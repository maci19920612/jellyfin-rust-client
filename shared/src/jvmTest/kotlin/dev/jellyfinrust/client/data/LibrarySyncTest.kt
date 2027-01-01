package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.data.db.KeyValueDao
import dev.jellyfinrust.client.data.db.KeyValueEntity
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class LibrarySyncTest {
    /** A server with 120 movies, and two shows: one with two seasons, one with its episodes straight in the series. */
    private inner class FakeServer : PageSource, SeriesSource {
        val calls = mutableListOf<String>()
        var down = false
        val movies = (1..120).map { movie("m$it") }
        val shows = listOf(series("s1"), series("s2"))

        override suspend fun page(libraryId: String, collectionType: String?, startIndex: Int, limit: Int): ItemsResult {
            if (down) throw ApiException.Network(RuntimeException("down"))
            calls += "page:$libraryId:$startIndex:$limit"
            val all = if (collectionType == "tvshows") shows else movies
            return ItemsResult(all.drop(startIndex).take(limit), all.size)
        }

        override suspend fun item(id: String): BaseItemDto = error("not needed: lists hold the items")

        override suspend fun seasons(seriesId: String): List<BaseItemDto> {
            calls += "seasons:$seriesId"
            return if (seriesId == "s1") listOf(BaseItemDto("a", "Season 1", "Season"), BaseItemDto("b", "Season 2", "Season")) else emptyList()
        }

        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
            calls += "episodes:$seriesId:$seasonId:$startIndex:$limit"
            return ItemsResult(listOf(episode("$seriesId-$seasonId-e1", seriesId)), 1)
        }
    }

    private class MemoryKeyValues : KeyValueDao {
        val values = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(entry: KeyValueEntity) {
            values[entry.key] = entry.value
        }
    }

    private val server = FakeServer()
    private val libraries = listOf(library("l1", "Movies", "movies"), library("l2", "Shows", "tvshows"))
    private fun sync(pauseMs: Long = 0) = LibrarySync(libraries = { libraries }, pages = server, series = server, pauseMs = pauseMs)

    @Test
    fun savesEveryPageOfEveryLibraryAsTheLibraryScreenAsksForThem() = runTest {
        sync().saveAll()
        val size = LibraryRepository.PAGE_SIZE
        assertEquals(listOf("page:l1:0:$size", "page:l1:50:$size", "page:l1:100:$size"), server.calls.filter { it.startsWith("page:l1") })
        assertEquals(listOf("page:l2:0:$size"), server.calls.filter { it.startsWith("page:l2") })
    }

    @Test
    fun savesEverySeasonAndItsEpisodesAsTheSeriesScreenAsksForThem() = runTest {
        sync().saveAll()
        val size = LibraryRepository.EPISODE_PAGE_SIZE
        assertEquals(
            listOf("seasons:s1", "episodes:s1:a:0:$size", "episodes:s1:b:0:$size", "seasons:s2", "episodes:s2:null:0:$size"),
            server.calls.filter { it.startsWith("seasons") || it.startsWith("episodes") },
        )
    }

    @Test
    fun runsWhenOnlineAndNotAgainUntilItIsDue() = runTest {
        val lastRuns = MemoryKeyValues()
        val state = MutableStateFlow(ConnectionState.Unknown)
        val owner = MutableStateFlow<Pair<String, String>?>("srv" to "u1")
        var now = 0L
        sync().start(backgroundScope, owner, state, lastRuns, clock = { now }, startDelayMs = 0)
        runCurrent()
        assertEquals(0, server.calls.size, "nothing while the server isn't known to be reachable")

        state.value = ConnectionState.Online
        runCurrent()
        val once = server.calls.size
        assertEquals(true, once > 0)

        state.value = ConnectionState.Offline; runCurrent()
        state.value = ConnectionState.Online; runCurrent()
        assertEquals(once, server.calls.size, "back online soon after: not due yet")

        now += LibrarySync.INTERVAL_MS
        state.value = ConnectionState.Offline; runCurrent()
        state.value = ConnectionState.Online; runCurrent()
        assertEquals(2 * once, server.calls.size)
    }

    @Test
    fun theFirstRunWaitsSoStartUpAndTheFirstScreenGoFirst() = runTest {
        val state = MutableStateFlow(ConnectionState.Online)
        sync().start(backgroundScope, MutableStateFlow("srv" to "u1"), state, MemoryKeyValues(), clock = { 0L }, startDelayMs = 10_000)
        runCurrent()
        advanceTimeBy(9_999)
        assertEquals(0, server.calls.size, "nothing yet")
        advanceTimeBy(2)
        runCurrent()
        assertEquals(true, server.calls.isNotEmpty())
    }

    @Test
    fun onlyTheFirstRunAfterStartWaitsNotEveryReturnFromOffline() = runTest {
        val state = MutableStateFlow(ConnectionState.Online)
        var now = 0L
        sync().start(backgroundScope, MutableStateFlow("srv" to "u1"), state, MemoryKeyValues(), clock = { now }, startDelayMs = 10_000)
        advanceTimeBy(10_001)
        runCurrent()
        val first = server.calls.size
        assertEquals(true, first > 0)

        now += LibrarySync.INTERVAL_MS // due again
        state.value = ConnectionState.Offline; runCurrent()
        state.value = ConnectionState.Online; runCurrent()
        assertEquals(2 * first, server.calls.size, "back from offline: no wait this time")
    }

    @Test
    fun signingBackInWaitsAgain() = runTest {
        val state = MutableStateFlow(ConnectionState.Online)
        val owner = MutableStateFlow<Pair<String, String>?>("srv" to "u1")
        var now = 0L
        sync().start(backgroundScope, owner, state, MemoryKeyValues(), clock = { now }, startDelayMs = 10_000)
        advanceTimeBy(10_001)
        runCurrent()
        val first = server.calls.size
        assertEquals(true, first > 0)

        owner.value = null; runCurrent()
        now += LibrarySync.INTERVAL_MS
        owner.value = "srv" to "u1"; runCurrent()
        assertEquals(first, server.calls.size, "a new sign-in waits first")
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(2 * first, server.calls.size)
    }

    @Test
    fun pausesBetweenPagesSoItNeverHogsAWeakProcessor() = runTest {
        sync(pauseMs = 100).saveAll()
        val fetches = server.calls.count { !it.startsWith("seasons") }
        assertEquals(fetches * 100L, testScheduler.currentTime)
    }

    @Test
    fun aFailedRunIsTriedAgainOnTheNextComeBack() = runTest {
        val lastRuns = MemoryKeyValues()
        val state = MutableStateFlow(ConnectionState.Online)
        server.down = true
        sync().start(backgroundScope, MutableStateFlow("srv" to "u1"), state, lastRuns, clock = { 0L }, startDelayMs = 0)
        runCurrent()
        server.down = false
        state.value = ConnectionState.Offline; runCurrent()
        state.value = ConnectionState.Online; runCurrent()
        assertEquals(true, server.calls.any { it.startsWith("page:l2") })
        advanceTimeBy(1)
    }

    @Test
    fun theBatterySaverPutsTheNextSyncOffButNotForGood() = runTest {
        val lastRuns = MemoryKeyValues().apply { values["librarySync:srv:u1"] = "0" }
        val owner = MutableStateFlow<Pair<String, String>?>("srv" to "u1")
        val batterySaver = MutableStateFlow(true)
        val state = MutableStateFlow(ConnectionState.Online)
        var now = LibrarySync.INTERVAL_MS + 1
        sync().start(backgroundScope, owner, state, lastRuns, clock = { now }, startDelayMs = 0, batterySaver = batterySaver)
        runCurrent()
        assertEquals(0, server.calls.size, "due, but put off")

        batterySaver.value = false
        runCurrent()
        val one = server.calls.size
        assertEquals(true, one > 0, "due, and no longer put off")

        batterySaver.value = true
        now += LibrarySync.BATTERY_SAVER_INTERVAL_MS + 1
        state.value = ConnectionState.Offline
        runCurrent()
        state.value = ConnectionState.Online
        advanceTimeBy(60_000)
        assertEquals(2 * one, server.calls.size, "left on, it is put off only so long")
    }

    @Test
    fun aLibraryNeverSavedIsSavedWithTheBatterySaverOnToo() = runTest {
        val owner = MutableStateFlow<Pair<String, String>?>("srv" to "u1")
        sync().start(backgroundScope, owner, MutableStateFlow(ConnectionState.Online), MemoryKeyValues(), clock = { 0L }, startDelayMs = 0, batterySaver = MutableStateFlow(true))
        runCurrent()
        assertEquals(true, server.calls.isNotEmpty())
    }

    @Test
    fun aRunUnderWayStopsWhenTheBatterySaverComesOn() = runTest {
        val lastRuns = MemoryKeyValues().apply { values["librarySync:srv:u1"] = "0" }
        val owner = MutableStateFlow<Pair<String, String>?>("srv" to "u1")
        val batterySaver = MutableStateFlow(false)
        sync(pauseMs = 100).start(backgroundScope, owner, MutableStateFlow(ConnectionState.Online), lastRuns, clock = { LibrarySync.INTERVAL_MS + 1 }, startDelayMs = 0, batterySaver = batterySaver)
        advanceTimeBy(150)
        val partial = server.calls.size
        assertEquals(true, partial > 0)

        batterySaver.value = true
        advanceTimeBy(10_000)
        assertEquals(partial, server.calls.size)
        assertEquals("0", lastRuns.values["librarySync:srv:u1"], "it isn't done")
    }
}

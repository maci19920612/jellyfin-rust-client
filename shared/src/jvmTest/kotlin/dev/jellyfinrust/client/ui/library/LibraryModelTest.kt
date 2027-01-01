package dev.jellyfinrust.client.ui.library

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.Connectivity
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.data.PageSource
import dev.jellyfinrust.client.data.SavedPageSource
import dev.jellyfinrust.client.data.credentials
import dev.jellyfinrust.client.playback.PlaybackReporter
import dev.jellyfinrust.client.playback.ReportQueue
import dev.jellyfinrust.client.playback.WatchStateChanges
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.inMemoryDb
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.testing.testSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryModelTest {
    private val all = (0 until 120).map { movie("m$it") }
    private val starts = mutableListOf<Int>()

    private fun TestScope.model(source: PageSource) = LibraryModel(source, "l1", "movies", StandardTestDispatcher(testScheduler))

    private val fake = PageSource { _, _, start, limit ->
        starts += start
        ItemsResult(all.drop(start).take(limit), all.size, start)
    }

    @Test
    fun firstPageLoads() = runTest {
        val m = model(fake)
        runCurrent()
        assertEquals(50, m.state.value.items.size)
        assertEquals(false, m.state.value.endReached)
        assertEquals(listOf(0), starts)
    }

    @Test
    fun nearEndLoadsNextPages() = runTest {
        val m = model(fake)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 10)
        runCurrent()
        assertEquals(listOf(0), starts) // far from the end
        m.loadMoreIfNeeded(lastVisibleIndex = 36)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        assertEquals(listOf(0, 50, 100), starts)
        assertEquals(120, m.state.value.items.size)
    }

    @Test
    fun noDuplicateRequestsWhileLoading() = runTest {
        val gate = CompletableDeferred<Unit>()
        var first = true
        val m = model { l, c, start, limit -> if (!first) gate.await(); first = false; fake.page(l, c, start, limit) }
        runCurrent()
        m.loadMoreIfNeeded(49)
        m.loadMoreIfNeeded(49)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 50), starts)
    }

    @Test
    fun stopsAtTotal() = runTest {
        val m = model(fake)
        runCurrent()
        repeat(5) { m.loadMoreIfNeeded(m.state.value.items.lastIndex); runCurrent() }
        assertEquals(listOf(0, 50, 100), starts)
    }

    @Test
    fun emptyPageEndsPagingEvenIfTotalSaysMore() = runTest {
        val m = model { _, _, start, limit -> ItemsResult(all.take(100).drop(start).take(limit), 120, start).also { starts += start } }
        runCurrent()
        repeat(6) { m.loadMoreIfNeeded(m.state.value.items.lastIndex); runCurrent() }
        assertEquals(listOf(0, 50, 100), starts)
        assertEquals(100, m.state.value.items.size)
        assertTrue(m.state.value.endReached)
    }

    @Test
    fun missingTotalPagesUntilAShortPage() = runTest {
        val m = model { _, _, start, limit -> ItemsResult(all.drop(start).take(limit), null, start).also { starts += start } }
        runCurrent()
        repeat(6) { m.loadMoreIfNeeded(m.state.value.items.lastIndex); runCurrent() }
        assertEquals(listOf(0, 50, 100), starts)
        assertEquals(120, m.state.value.items.size)
        assertTrue(m.state.value.endReached)
    }

    @Test
    fun itemRepeatedOnTheNextPageIsShownOnce() = runTest {
        // Page 2 starts one item early, as when an item was added to page 1 between requests.
        val m = model { _, _, start, limit ->
            val from = if (start == 0) 0 else start - 1
            ItemsResult(all.drop(from).take(limit), all.size + 1, start).also { starts += start }
        }
        runCurrent()
        m.loadMoreIfNeeded(49)
        runCurrent()
        val ids = m.state.value.items.map { it.id }
        assertEquals(ids.distinct(), ids)
        assertEquals(99, ids.size)
        m.loadMoreIfNeeded(98)
        runCurrent()
        assertEquals(listOf(0, 50, 100), starts) // offsets follow the server, not the deduplicated count
    }

    @Test
    fun pageOfOnlyRepeatsFetchesTheNextOne() = runTest {
        val many = (0 until 200).map { movie("m$it") }
        val m = model { _, _, start, limit ->
            starts += start
            val from = if (start == 50) 0 else start // page 2 repeats page 1 exactly
            ItemsResult(many.drop(from).take(limit), many.size, start)
        }
        runCurrent()
        m.loadMoreIfNeeded(49)
        runCurrent()
        assertEquals(listOf(0, 50, 100), starts)
        assertEquals(100, m.state.value.items.size)
        assertEquals(false, m.state.value.loadingMore)
    }

    @Test
    fun serverThatIgnoresStartIndexDoesNotLoopForever() = runTest {
        val m = model { _, _, start, limit -> starts += start; ItemsResult(all.take(limit), null, start) }
        runCurrent()
        m.loadMoreIfNeeded(49)
        runCurrent()
        assertTrue(starts.size <= 4, "starts $starts")
        assertTrue(m.state.value.endReached)
        assertEquals(50, m.state.value.items.size)
    }

    @Test
    fun errorKeepsItemsAndRetries() = runTest {
        var fail = false
        val m = model { l, c, start, limit -> if (fail) throw ApiException.Network(IOException("x")) else fake.page(l, c, start, limit) }
        runCurrent()
        fail = true
        m.loadMoreIfNeeded(49)
        runCurrent()
        assertEquals(50, m.state.value.items.size)
        assertEquals("Can't reach the server", m.state.value.error)
        fail = false
        m.retry()
        runCurrent()
        assertEquals(100, m.state.value.items.size)
        assertNull(m.state.value.error)
    }

    private val changes = WatchStateChanges()
    private val byIdRequests = mutableListOf<List<String>>()
    private var positions = mapOf<String, Long>()
    private var byIdFails = false
    private val byIds = ItemsByIdSource { ids ->
        byIdRequests += ids
        if (byIdFails) throw ApiException.Network(IOException("x"))
        ids.map { movie(it, positionTicks = positions[it] ?: 0) }
    }
    private val waited = mutableListOf<String>()

    private fun TestScope.refreshingModel(source: PageSource = fake, collectionType: String = "movies") = LibraryModel(
        source, "l1", collectionType, StandardTestDispatcher(testScheduler),
        beforeRefresh = { waited += "reports" }, changes = changes, byIds = byIds,
    )

    @Test
    fun comingBackWithoutPlayingMakesNoRequest() = runTest {
        val m = refreshingModel()
        m.onShown()
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        starts.clear()
        m.onShown() // back from a movie that was only looked at
        runCurrent()
        assertEquals(emptyList(), starts)
        assertEquals(emptyList(), byIdRequests)
        assertEquals(emptyList(), waited)
    }

    @Test
    fun aPlayedMovieIsFetchedAloneAndSwappedInPlace() = runTest {
        val m = refreshingModel()
        m.onShown()
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        starts.clear()
        changes.record(listOf("m70", "elsewhere")) // played from 0 to 20 %; another, not in this library
        positions = mapOf("m70" to 120_000_000L)
        m.onShown()
        runCurrent()
        assertEquals(listOf("reports"), waited) // after the stop report reached the server
        assertEquals(listOf(listOf("m70")), byIdRequests) // one request, only what's in the grid
        assertEquals(emptyList(), starts) // no pages again
        val items = m.state.value.items
        assertEquals(all.take(100).map { it.id }, items.map { it.id }) // same items in the same order
        assertEquals(120_000_000L, items[70].userData?.playbackPositionTicks)
        m.onShown() // nothing new since
        runCurrent()
        assertEquals(1, byIdRequests.size)
        m.loadMoreIfNeeded(lastVisibleIndex = 90) // paging carries on where it was
        runCurrent()
        assertEquals(listOf(100), starts)
        assertEquals(120, m.state.value.items.size)
    }

    @Test
    fun aPlayedEpisodeRefreshesItsSeriesPoster() = runTest {
        val shows = (0 until 3).map { series("s$it") }
        val m = refreshingModel(PageSource { _, _, start, limit -> ItemsResult(shows.drop(start).take(limit), shows.size, start) }, "tvshows")
        m.onShown()
        runCurrent()
        changes.record(listOf("e9", "s1")) // what the reporter records for an episode of s1
        m.onShown()
        runCurrent()
        assertEquals(listOf(listOf("s1")), byIdRequests)
    }

    @Test
    fun aFailedRefreshKeepsWhatIsShownAndTriesAgainNextTime() = runTest {
        val m = refreshingModel()
        m.onShown()
        runCurrent()
        changes.record(listOf("m3"))
        byIdFails = true
        m.onShown()
        runCurrent()
        assertEquals(50, m.state.value.items.size)
        assertNull(m.state.value.error) // a quiet refresh: no error over the grid
        byIdFails = false
        positions = mapOf("m3" to 60_000_000L)
        m.onShown()
        runCurrent()
        assertEquals(listOf(listOf("m3"), listOf("m3")), byIdRequests)
        assertEquals(60_000_000L, m.state.value.items[3].userData?.playbackPositionTicks)
    }

    @Test
    fun aPageLandingAfterTheRefreshKeepsTheRefreshedItem() = runTest {
        val reportsIn = CompletableDeferred<Unit>()
        val secondPage = CompletableDeferred<Unit>()
        val source = PageSource { l, c, start, limit ->
            if (start == 50) secondPage.await()
            fake.page(l, c, start, limit)
        }
        val m = LibraryModel(
            source, "l1", "movies", StandardTestDispatcher(testScheduler),
            beforeRefresh = { reportsIn.await() }, changes = changes, byIds = byIds,
        )
        runCurrent()
        changes.record(listOf("m3")) // played from 10 % to 60 %
        positions = mapOf("m3" to 360_000_000L)
        m.onShown() // 1. waits for the stop report
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40) // 2. the next page is asked for meanwhile
        runCurrent()
        reportsIn.complete(Unit) // 3. the refresh swaps in the new m3
        runCurrent()
        assertEquals(360_000_000L, m.state.value.items[3].userData?.playbackPositionTicks)
        secondPage.complete(Unit) // 4. then the page lands
        runCurrent()
        assertEquals(100, m.state.value.items.size)
        assertEquals(360_000_000L, m.state.value.items[3].userData?.playbackPositionTicks)
    }

    @Test
    fun aFailedPageLoadsAgainWhenTheServerIsBack() = runTest {
        var fail = false
        val m = model { l, c, start, limit -> if (fail) throw ApiException.Network(IOException("x")) else fake.page(l, c, start, limit) }
        runCurrent()
        fail = true
        m.loadMoreIfNeeded(lastVisibleIndex = 49)
        runCurrent()
        assertEquals("Can't reach the server", m.state.value.error)
        fail = false
        m.onServerBack()
        runCurrent()
        assertNull(m.state.value.error)
        assertEquals(100, m.state.value.items.size)
    }

    @Test
    fun aLoadedLibraryFetchesNothingWhenTheServerIsBack() = runTest {
        val m = model(fake)
        runCurrent()
        m.onServerBack()
        runCurrent()
        assertEquals(listOf(0), starts)
    }

    @Test
    fun aPageInFlightWhenTheServerIsBackLoadsAgainIfItFails() = runTest {
        val stale = CompletableDeferred<Unit>()
        var calls = 0
        val m = model { l, c, start, limit ->
            if (++calls == 1) { stale.await(); throw ApiException.Network(IOException("x")) }
            fake.page(l, c, start, limit)
        }
        runCurrent()
        m.onServerBack()
        runCurrent()
        stale.complete(Unit)
        runCurrent()
        assertNull(m.state.value.error)
        assertEquals(50, m.state.value.items.size)
    }

    // Swipe to refresh. [serverItems] is what the server has now; [calls] is what the refresh asked it for.
    private var serverItems = all
    private val calls = mutableListOf<String>()
    private var reachable = true
    private var checkGate = CompletableDeferred(Unit)
    private var answerGate = CompletableDeferred(Unit)
    private var answerFails = false
    private val paged = PageSource { _, _, start, limit ->
        starts += start
        ItemsResult(serverItems.drop(start).take(limit), serverItems.size, start)
    }

    private fun TestScope.pullable(available: Flow<List<BaseItemDto>> = emptyFlow(), source: PageSource = paged) = LibraryModel(
        source, "l1", "movies", StandardTestDispatcher(testScheduler),
        beforeRefresh = { calls += "reports" }, changes = changes, byIds = byIds,
        fromServer = { _, _, start, limit ->
            calls += "page $start"
            val answer = ItemsResult(serverItems.drop(start).take(limit), serverItems.size, start)
            answerGate.await()
            if (answerFails) throw ApiException.Network(IOException("x"))
            answer
        },
        checkServer = { calls += "check"; checkGate.await(); reachable },
        available = available,
    )

    private fun TestScope.loadAll(m: LibraryModel) {
        runCurrent()
        repeat(2) { m.loadMoreIfNeeded(m.state.value.items.lastIndex); runCurrent() }
        assertEquals(120, m.state.value.items.size)
        assertTrue(m.state.value.endReached)
        m.loadMoreIfNeeded(lastVisibleIndex = 8) // scrolled back up
        starts.clear()
    }

    private fun LibraryModel.ids() = state.value.items.map { it.id }

    @Test
    fun aRefreshPutsTheServersFirstPageInPlaceOfTheItems() = runTest {
        val m = pullable()
        loadAll(m)
        serverItems = listOf(movie("new")) + all.filter { it.id != "m3" }
        answerGate = CompletableDeferred()
        m.refresh()
        runCurrent()
        assertEquals(listOf("check", "reports", "page 0"), calls)
        assertTrue(m.refreshing.value)
        assertEquals(all.map { it.id }, m.ids()) // they stay until the answer is in
        assertEquals(false, m.state.value.loadingMore)
        answerGate.complete(Unit)
        runCurrent()
        assertEquals(false, m.refreshing.value)
        assertEquals(serverItems.take(50).map { it.id }, m.ids())
        assertEquals(false, m.state.value.endReached)
        repeat(3) { m.loadMoreIfNeeded(m.state.value.items.lastIndex); runCurrent() }
        assertEquals(listOf(50, 100), starts)
        assertEquals(serverItems.map { it.id }, m.ids())
        assertTrue(m.state.value.endReached)
    }

    @Test
    fun aFailedRefreshLeavesTheItemsAndThePagingAsTheyWere() = runTest {
        val m = pullable()
        runCurrent()
        val before = m.state.value
        serverItems = all.drop(1)
        reachable = false
        m.refresh()
        runCurrent()
        assertEquals(listOf("check"), calls) // a server that isn't there is asked nothing more
        assertEquals(before, m.state.value)
        assertEquals(false, m.refreshing.value)
        reachable = true
        answerFails = true
        m.refresh()
        runCurrent()
        assertEquals(listOf("check", "check", "reports", "page 0"), calls)
        assertEquals(before, m.state.value)
        assertEquals(false, m.refreshing.value)
        starts.clear()
        m.loadMoreIfNeeded(lastVisibleIndex = 49)
        runCurrent()
        // Paging goes on where it was. One item less than before, so the first page is asked for again: m50 has moved to it.
        assertEquals(listOf(50, 0), starts)
        assertEquals(serverItems.take(100).map { it.id }, m.ids())
    }

    @Test
    fun anErrorWithNothingLoadedStaysWhileARefreshRunsAndWhenItFails() = runTest {
        reachable = false
        var up = false
        val m = pullable { l, c, start, limit -> if (up) paged.page(l, c, start, limit) else throw ApiException.Network(IOException("x")) }
        runCurrent()
        assertEquals("Can't reach the server", m.state.value.error)
        checkGate = CompletableDeferred()
        m.refresh()
        runCurrent()
        assertEquals("Can't reach the server", m.state.value.error)
        checkGate.complete(Unit)
        runCurrent()
        assertEquals("Can't reach the server", m.state.value.error)
        assertEquals(false, m.refreshing.value)
        up = true
        reachable = true
        m.refresh()
        runCurrent()
        assertNull(m.state.value.error)
        assertEquals(50, m.state.value.items.size)
    }

    @Test
    fun aLibraryThatWasEmptiedIsEmptyAfterARefresh() = runTest {
        val m = pullable()
        runCurrent()
        serverItems = emptyList()
        m.refresh()
        runCurrent()
        assertEquals(LibraryState(endReached = true), m.state.value)
        serverItems = all
        m.refresh() // and it fills again
        runCurrent()
        assertEquals(50, m.state.value.items.size)
        assertEquals(false, m.state.value.endReached)
    }

    @Test
    fun onlyOneRefreshRunsAtATime() = runTest {
        val m = pullable()
        runCurrent()
        checkGate = CompletableDeferred()
        m.refresh()
        m.refresh()
        runCurrent()
        m.refresh()
        checkGate.complete(Unit)
        runCurrent()
        assertEquals(listOf("check", "reports", "page 0"), calls)
        m.refresh() // the next one can start
        runCurrent()
        assertEquals(6, calls.size)
    }

    @Test
    fun aPageOnItsWayIsDroppedWhenTheRefreshReplacesTheList() = runTest {
        val second = CompletableDeferred<Unit>()
        var hang = true
        val m = pullable { l, c, start, limit ->
            val answer = paged.page(l, c, start, limit) // as the server had it when it was asked
            if (start == 50 && hang) second.await()
            answer
        }
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 8) // scrolled back up, and pulled
        serverItems = (0 until 70).map { movie("n$it") }
        m.refresh()
        runCurrent()
        assertEquals(serverItems.take(50).map { it.id }, m.ids())
        assertEquals(false, m.state.value.loadingMore)
        second.complete(Unit) // the old page lands after all
        runCurrent()
        assertEquals(serverItems.take(50).map { it.id }, m.ids())
        hang = false
        starts.clear()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        assertEquals(listOf(50), starts)
        assertEquals(serverItems.map { it.id }, m.ids())
    }

    @Test
    fun aFirstPageOnItsWayIsDroppedToo() = runTest {
        val first = CompletableDeferred<Unit>()
        val m = pullable { l, c, start, limit -> paged.page(l, c, start, limit).also { first.await() } }
        runCurrent()
        serverItems = listOf(movie("new"))
        m.refresh()
        runCurrent()
        first.complete(Unit)
        runCurrent()
        assertEquals(listOf("new"), m.ids())
        assertTrue(m.state.value.endReached)
    }

    @Test
    fun aDroppedPageThatFailsShowsNoErrorOverTheNewList() = runTest {
        val m = pullable { l, c, start, limit ->
            if (start == 50) try { awaitCancellation() } catch (_: Exception) { throw ApiException.Network(IOException("closed")) }
            paged.page(l, c, start, limit)
        }
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 8)
        m.refresh()
        runCurrent()
        assertEquals(LibraryState(all.take(50)), m.state.value)
    }

    @Test
    fun aDroppedPageThatCannotBeStoppedIsNotAddedToTheNewList() = runTest {
        val second = CompletableDeferred<Unit>()
        val m = pullable { l, c, start, limit ->
            paged.page(l, c, start, limit).also { if (start == 50) withContext(NonCancellable) { second.await() } }
        }
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 8)
        serverItems = (0 until 70).map { movie("n$it") }
        m.refresh()
        runCurrent()
        second.complete(Unit)
        runCurrent()
        assertEquals(LibraryState(serverItems.take(50)), m.state.value)
    }

    @Test
    fun aPageOnItsWayStillArrivesWhenTheRefreshFails() = runTest {
        val second = CompletableDeferred<Unit>()
        val m = pullable { l, c, start, limit -> if (start == 50) second.await(); paged.page(l, c, start, limit) }
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        reachable = false
        m.refresh()
        runCurrent()
        assertTrue(m.state.value.loadingMore)
        second.complete(Unit)
        runCurrent()
        assertEquals(100, m.state.value.items.size)
        assertEquals(false, m.state.value.loadingMore)
    }

    @Test
    fun theNextPageComesByItselfWhenTheEndOfTheNewListIsInView() = runTest {
        // A screen that shows nearly the whole first page: the grid reports its last item once, not again for a list of the same size.
        val m = pullable()
        runCurrent()
        checkGate = CompletableDeferred()
        m.refresh()
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 45)
        checkGate.complete(Unit)
        runCurrent()
        assertEquals(100, m.state.value.items.size)
        assertEquals(50, starts.last())
    }

    @Test
    fun aWatchStateAskedForBeforeTheRefreshDoesNotReplaceItsNewerOne() = runTest {
        val reportsIn = CompletableDeferred<Unit>()
        var askedAgain = 0
        val m = LibraryModel(
            paged, "l1", "movies", StandardTestDispatcher(testScheduler), changes = changes,
            byIds = { ids -> askedAgain++; reportsIn.await(); ids.map { movie(it, positionTicks = 1) } },
            fromServer = paged,
        )
        runCurrent()
        changes.record(listOf("m3"))
        m.onShown() // hangs
        runCurrent()
        serverItems = all.map { if (it.id == "m3") movie("m3", positionTicks = 2) else it }
        m.refresh()
        runCurrent()
        reportsIn.complete(Unit)
        runCurrent()
        assertEquals(2, m.state.value.items[3].userData?.playbackPositionTicks)
        m.onShown() // the refresh brought it already
        runCurrent()
        assertEquals(1, askedAgain)
    }

    @Test
    fun whatWasPlayedWhileARefreshRanIsAskedForAgain() = runTest {
        answerGate = CompletableDeferred()
        val m = pullable()
        runCurrent()
        m.refresh() // its answer is from before the playback
        runCurrent()
        changes.record(listOf("m3"))
        positions = mapOf("m3" to 7L)
        m.onShown()
        runCurrent()
        assertEquals(7, m.state.value.items[3].userData?.playbackPositionTicks)
        answerGate.complete(Unit)
        runCurrent()
        assertEquals(7, m.state.value.items[3].userData?.playbackPositionTicks)
    }

    /** As the player's: it says through [changes] what a playback changes. */
    private fun TestScope.reporter() = PlaybackReporter(
        JellyfinApi(createHttpClient(MockServer().engine), ClientInfo("Mac", "d")) { testSession.credentials() },
        inMemoryDb().playbackPositionDao(), Connectivity(backgroundScope, probe = { true }), { testSession }, { 0L }, ReportQueue(backgroundScope), changes,
    )

    private fun serverHas(position: Long) {
        positions = mapOf("m3" to position)
        serverItems = all.map { if (it.id == "m3") movie("m3", positionTicks = position) else it }
    }

    @Test
    fun aRefreshThatEndsDuringPlaybackDoesNotHideWhereItStopped() = runTest {
        answerGate = CompletableDeferred()
        val m = pullable()
        runCurrent()
        m.refresh() // slow: its first page is still on its way when a movie is opened and played
        runCurrent()
        val reporter = reporter()
        reporter.begin(movie("m3"), "ms", storeLocally = false, startPositionMs = 0)
        serverHas(position = 1)
        answerGate.complete(Unit)
        runCurrent()
        assertEquals(1, m.state.value.items[3].userData?.playbackPositionTicks)
        serverHas(position = 99)
        reporter.end(99, 100, ended = false)
        m.onShown()
        runCurrent()
        assertEquals(99, m.state.value.items[3].userData?.playbackPositionTicks)
    }

    @Test
    fun aRefreshWhoseCheckEndsDuringPlaybackDoesNotHideWhereItStopped() = runTest {
        checkGate = CompletableDeferred()
        val m = pullable()
        runCurrent()
        m.refresh() // still checking the server
        runCurrent()
        val reporter = reporter()
        reporter.begin(movie("m3"), "ms", storeLocally = false, startPositionMs = 0)
        serverHas(position = 1)
        checkGate.complete(Unit)
        runCurrent()
        assertEquals(1, m.state.value.items[3].userData?.playbackPositionTicks)
        serverHas(position = 99)
        reporter.end(99, 100, ended = false)
        m.onShown()
        runCurrent()
        assertEquals(99, m.state.value.items[3].userData?.playbackPositionTicks)
    }

    @Test
    fun theServerComingBackDuringARefreshAsksForNothingTwice() = runTest {
        var up = false
        val m = pullable { l, c, start, limit -> if (up) paged.page(l, c, start, limit) else throw ApiException.Network(IOException("x")) }
        runCurrent()
        up = true
        answerGate = CompletableDeferred()
        m.refresh()
        runCurrent()
        m.onServerBack() // what the refresh's own check found
        runCurrent()
        assertEquals(emptyList(), starts)
        assertEquals("Can't reach the server", m.state.value.error)
        answerGate.complete(Unit)
        runCurrent()
        assertEquals(emptyList(), starts)
        assertEquals(50, m.state.value.items.size)
    }

    @Test
    fun whatIsAvailableOfflineIsListedWithoutChangingThePaging() = runTest {
        val available = MutableStateFlow(emptyList<BaseItemDto>())
        val m = LibraryModel(fake, "l1", "movies", StandardTestDispatcher(testScheduler), available = available)
        runCurrent()
        assertEquals(emptyList(), m.state.value.available)
        available.value = listOf(movie("m3"), movie("m110"))
        runCurrent()
        assertEquals(listOf("m3", "m110"), m.state.value.available.map { it.id })
        assertEquals(all.take(50), m.state.value.items)
        assertEquals(listOf(0), starts)
        m.loadMoreIfNeeded(lastVisibleIndex = 49)
        runCurrent()
        assertEquals(listOf(0, 50), starts)
        available.value = emptyList()
        runCurrent()
        assertEquals(emptyList(), m.state.value.available)
        assertEquals(all.take(100), m.state.value.items)
    }

    @Test
    fun aRefreshWhileOfflineLeavesWhatIsAvailableToTheConnection() = runTest {
        val available = MutableStateFlow(listOf(movie("m3"), movie("m110")))
        val m = pullable(available = available)
        runCurrent()
        val before = m.state.value
        reachable = false
        m.refresh()
        runCurrent()
        assertEquals(before, m.state.value)
        // The server is back, and its answer is in before the groups are told.
        reachable = true
        serverItems = listOf(movie("new")) + all
        starts.clear()
        m.refresh()
        runCurrent()
        assertEquals("new", m.ids().first())
        assertEquals(available.value, m.state.value.available)
        available.value = emptyList()
        runCurrent()
        assertEquals(emptyList(), m.state.value.available)
        m.loadMoreIfNeeded(lastVisibleIndex = 49)
        runCurrent()
        assertEquals(listOf(50), starts)
        assertEquals(serverItems.take(100).map { it.id }, m.ids())
    }

    @Test
    fun aPlayedItemIsRefreshedInBothGroups() = runTest {
        positions = mapOf("m3" to 60_000_000, "m4" to 60_000_000)
        val m = pullable(available = MutableStateFlow(listOf(movie("m3"))))
        runCurrent()
        changes.record(listOf("m3", "m4"))
        m.onShown()
        runCurrent()
        val groups = m.state.value.groups()
        val fresh = byIds.itemsByIds(listOf("m3", "m4"))
        assertTrue(fresh.none { it in all })
        assertEquals(fresh[0], groups.available.single())
        assertEquals(fresh[1], groups.rest.single { it.id == "m4" })
    }

    private fun savedOf(items: List<BaseItemDto>) = SavedPageSource { _, _, start, limit ->
        val slice = items.drop(start).take(limit)
        if (slice.isEmpty() && start > 0) null else ItemsResult(slice, items.size, start)
    }

    private fun TestScope.savedModel(
        source: PageSource,
        saved: SavedPageSource,
        available: Flow<List<BaseItemDto>> = emptyFlow(),
        checkServer: suspend () -> Boolean = { true },
    ) = LibraryModel(
        source, "l1", "movies", StandardTestDispatcher(testScheduler),
        beforeRefresh = { waited += "reports" }, changes = changes, byIds = byIds,
        fromServer = source, checkServer = checkServer, saved = saved, available = available,
    )

    @Test
    fun savedPagesShowAtOnceWhileServerHangs() = runTest {
        val m = savedModel(
            source = { _, _, start, _ -> starts += start; awaitCancellation() },
            saved = savedOf(all),
        )
        runCurrent()
        assertEquals(all.take(50), m.state.value.items)
        assertEquals(false, m.state.value.loadingMore)
        assertNull(m.state.value.error)
        assertEquals(listOf(0), starts)

        // Long library: later saved pages load immediately without waiting for the hanging refresh.
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        assertEquals(all.take(100), m.state.value.items)
        assertEquals(false, m.state.value.loadingMore)
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        assertEquals(all, m.state.value.items)
        assertTrue(m.state.value.endReached)
        assertEquals(listOf(0), starts) // no duplicate hanging refresh
    }

    @Test
    fun savedPagesAreReplacedByFreshPagesWithNoLoadingBetween() = runTest {
        val gate = CompletableDeferred<Unit>()
        val savedItems = (0 until 50).map { movie("m$it", "Saved $it") }
        val freshItems = (0 until 50).map { movie("m$it", "Fresh $it") }
        val m = savedModel(
            source = { _, _, start, limit -> gate.await(); ItemsResult(freshItems.drop(start).take(limit), freshItems.size, start) },
            saved = savedOf(savedItems),
        )
        val states = mutableListOf<LibraryState>()
        backgroundScope.launch { m.state.collect { states += it } }
        runCurrent()
        assertEquals(savedItems.map { it.name }, m.state.value.items.map { it.name })
        gate.complete(Unit)
        runCurrent()
        assertEquals(freshItems.map { it.name }, m.state.value.items.map { it.name })
        assertTrue(states.none { it.loadingMore }, "should never show loading spinner while saved pages exist: $states")
        assertTrue(states.drop(1).none { it.items.isEmpty() }, "should never blank the list between saved and fresh")
    }

    @Test
    fun failedBackgroundRefreshLeavesSavedListInPlaceAndRetriesWhenServerIsBack() = runTest {
        var up = false
        val savedItems = (0 until 50).map { movie("m$it", "Saved $it") }
        val freshItems = (0 until 50).map { movie("m$it", "Fresh $it") }
        val m = savedModel(
            source = { _, _, start, limit ->
                if (!up) throw ApiException.Network(IOException("timeout"))
                ItemsResult(freshItems.drop(start).take(limit), freshItems.size, start)
            },
            saved = savedOf(savedItems),
        )
        runCurrent()
        assertEquals(savedItems, m.state.value.items)
        assertNull(m.state.value.error)
        assertEquals(false, m.state.value.loadingMore)

        up = true
        m.onServerBack()
        runCurrent()
        assertEquals(freshItems, m.state.value.items)
        assertNull(m.state.value.error)
    }

    @Test
    fun itemsAddedAtStartAcrossMultipleSavedPagesNeitherDuplicateNorOmit() = runTest {
        val gate0 = CompletableDeferred<Unit>()
        val gate50 = CompletableDeferred<Unit>()
        val gate100 = CompletableDeferred<Unit>()
        val updated = listOf(movie("new1"), movie("new2")) + all // 122 items
        val m = savedModel(
            source = { _, _, start, limit ->
                starts += start
                when (start) {
                    0 -> gate0.await()
                    50 -> gate50.await()
                    100 -> gate100.await()
                }
                ItemsResult(updated.drop(start).take(limit), updated.size, start)
            },
            saved = savedOf(all),
        )
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        assertEquals(all.map { it.id }, m.ids())

        gate0.complete(Unit)
        runCurrent()
        assertEquals(m.ids().distinct(), m.ids()) // no duplicates after page 0
        gate50.complete(Unit)
        runCurrent()
        assertEquals(m.ids().distinct(), m.ids()) // no duplicates after page 50
        gate100.complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 50, 100), starts)
        assertEquals(updated.map { it.id }, m.ids())
        assertTrue(m.state.value.endReached)
    }

    @Test
    fun itemsRemovedAcrossMultipleSavedPagesNeitherDuplicateNorOmit() = runTest {
        val gate0 = CompletableDeferred<Unit>()
        val gate50 = CompletableDeferred<Unit>()
        val gate100 = CompletableDeferred<Unit>()
        val updated = all.filter { it.id != "m2" && it.id != "m51" } // 118 items
        val m = savedModel(
            source = { _, _, start, limit ->
                starts += start
                when (start) {
                    0 -> gate0.await()
                    50 -> gate50.await()
                    100 -> gate100.await()
                }
                ItemsResult(updated.drop(start).take(limit), updated.size, start)
            },
            saved = savedOf(all),
        )
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        gate0.complete(Unit)
        runCurrent()
        assertEquals(m.ids().distinct(), m.ids())
        gate50.complete(Unit)
        runCurrent()
        assertEquals(m.ids().distinct(), m.ids())
        gate100.complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 50, 100), starts)
        assertEquals(updated.map { it.id }, m.ids())
        assertTrue(m.state.value.endReached)
    }

    @Test
    fun whenTheRefreshStopsHalfWayNothingIsLeftOutOrListedTwice() = runTest {
        val updated = listOf(movie("new1"), movie("new2")) + all
        val firstPage = CompletableDeferred<Unit>()
        var fails = true
        val m = savedModel(
            source = { _, _, start, limit ->
                if (start == 0) firstPage.await() else if (fails) throw ApiException.Network(IOException("timeout"))
                ItemsResult(updated.drop(start).take(limit), updated.size, start)
            },
            saved = savedOf(all),
        )
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        firstPage.complete(Unit)
        runCurrent()
        // The new ones pushed m48 and m49 to the second page, which the server didn't give.
        assertEquals(updated.map { it.id }, m.ids())
        assertNull(m.state.value.error)
        fails = false
        m.onServerBack()
        runCurrent()
        assertEquals(updated.map { it.id }, m.ids())
    }

    @Test
    fun anItemRemovedWhileTheSavedPagesAreRefreshedLeavesNoOtherOut() = runTest {
        var server = all
        val m = savedModel(
            source = { _, _, start, limit ->
                starts += start
                ItemsResult(server.drop(start).take(limit), server.size, start).also { if (starts.size == 1) server = all.drop(1) }
            },
            saved = savedOf(all),
        )
        // Both pages are on screen before the server answers the first.
        m.loadMoreIfNeeded(lastVisibleIndex = 0)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        assertEquals(all.drop(1).map { it.id }, m.ids()) // m50 moved to the first page after that was answered
        assertTrue(m.state.value.endReached)
    }

    @Test
    fun anItemRemovedBetweenTwoPagesOfAScrolledLibraryLeavesNoOtherOut() = runTest {
        var server = all
        val m = model { _, _, start, limit -> starts += start; ItemsResult(server.drop(start).take(limit), server.size, start) }
        runCurrent()
        server = all.drop(1)
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        assertEquals(listOf(0, 50, 0), starts)
        assertEquals(all.subList(1, 100).map { it.id } + "m100", m.ids())
    }

    @Test
    fun whatTheServerSaysOfTheLibraryIsNotHiddenByItsSavedPages() = runTest {
        for (word in listOf(ApiException.NotFound(), ApiException.ServerMoved("http://new"))) {
            val m = savedModel(source = { _, _, _, _ -> throw word }, saved = savedOf(all), available = MutableStateFlow(listOf(all[3])))
            runCurrent()
            assertEquals(emptyList(), m.state.value.items)
            assertEquals(word.message, m.state.value.error)
            assertEquals(listOf(all[3]), m.state.value.available)
            m.dispose()
        }
    }

    @Test
    fun aProxyThatAnswersForAServerThatIsDownLeavesTheSavedPages() = runTest {
        val m = savedModel(source = { _, _, _, _ -> throw ApiException.NotFound() }, saved = savedOf(all), checkServer = { false })
        runCurrent()
        assertEquals(all.take(50), m.state.value.items)
        assertNull(m.state.value.error)
    }

    @Test
    fun pagesTheServerGaveStayWhenALaterOneIsNotFound() = runTest {
        val m = savedModel(
            source = { _, _, start, limit -> if (start > 0) throw ApiException.NotFound(); ItemsResult(all.take(limit), all.size, 0) },
            saved = savedOf(all),
        )
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        assertEquals(all.take(100), m.state.value.items)
        assertNull(m.state.value.error)
    }

    @Test
    fun aSwipeThatLearnsTheLibraryIsGoneShowsIt() = runTest {
        val m = LibraryModel(
            { _, _, _, _ -> awaitCancellation() }, "l1", "movies", StandardTestDispatcher(testScheduler),
            fromServer = { _, _, _, _ -> throw ApiException.NotFound() }, saved = savedOf(all),
        )
        runCurrent()
        m.refresh()
        runCurrent()
        assertEquals(emptyList(), m.state.value.items)
        assertEquals("Not found on the server", m.state.value.error)
    }

    @Test
    fun aPageThatArrivesWhileASwipeChecksAnErrorStays() = runTest {
        val page = CompletableDeferred<Unit>()
        val secondCheck = CompletableDeferred<Boolean>()
        var checks = 0
        val m = LibraryModel(
            { _, _, start, limit -> page.await(); ItemsResult(all.drop(start).take(limit), all.size, start) },
            "l1", "movies", StandardTestDispatcher(testScheduler),
            fromServer = { _, _, _, _ -> throw ApiException.NotFound() }, saved = savedOf(all),
            checkServer = { if (++checks == 1) true else secondCheck.await() },
        )
        runCurrent()
        m.refresh()
        runCurrent()
        page.complete(Unit)
        runCurrent()
        secondCheck.complete(true)
        runCurrent()
        assertEquals(2, checks)
        assertEquals(all.take(50), m.state.value.items)
        assertNull(m.state.value.error)
    }

    @Test
    fun aSwipeKeepsWhatNewItemsPushToAPageThatDoesNotAnswer() = runTest {
        val updated = listOf(movie("new1"), movie("new2")) + all
        var hangs = true
        val m = LibraryModel(
            { _, _, start, limit -> if (hangs) awaitCancellation(); ItemsResult(updated.drop(start).take(limit), updated.size, start) },
            "l1", "movies", StandardTestDispatcher(testScheduler),
            fromServer = { _, _, start, limit -> ItemsResult(updated.drop(start).take(limit), updated.size, start) },
            saved = savedOf(all),
        )
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.refresh()
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        assertEquals(updated.take(102).map { it.id }, m.ids())
    }

    @Test
    fun aSwipeThatFailsByItselfLeavesTheRefreshOfTheSavedPagesRunning() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fresh = all.map { it.copy(name = "Fresh ${it.id}") }
        val m = LibraryModel(
            { _, _, start, limit -> gate.await(); ItemsResult(fresh.drop(start).take(limit), fresh.size, start) },
            "l1", "movies", StandardTestDispatcher(testScheduler),
            fromServer = { _, _, _, _ -> throw ApiException.Http(500) }, saved = savedOf(all),
        )
        runCurrent()
        m.refresh()
        runCurrent()
        assertEquals(all.take(50), m.state.value.items)
        gate.complete(Unit)
        runCurrent()
        assertEquals(fresh.take(50), m.state.value.items)
    }

    @Test
    fun libraryShrunkBehindLoadedTailDropsTailPagesWithoutFetchingThem() = runTest {
        val gate0 = CompletableDeferred<Unit>()
        val shrunk = all.take(40)
        val m = savedModel(
            source = { _, _, start, limit ->
                starts += start
                if (start == 0) gate0.await()
                ItemsResult(shrunk.drop(start).take(limit), shrunk.size, start)
            },
            saved = savedOf(all),
        )
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 40)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        assertEquals(120, m.state.value.items.size)
        gate0.complete(Unit)
        runCurrent()
        assertEquals(listOf(0), starts)
        assertEquals(shrunk.map { it.id }, m.ids())
        assertTrue(m.state.value.endReached)
        assertNull(m.state.value.error)
    }

    @Test
    fun libraryEmptiedShowsEmptyAfterBackgroundRefresh() = runTest {
        val m = savedModel(
            source = { _, _, _, _ -> ItemsResult(emptyList(), 0, 0) },
            saved = savedOf(all),
        )
        runCurrent()
        assertEquals(LibraryState(endReached = true), m.state.value)
    }

    @Test
    fun aSavedPageThatGrewLoadsTheNextPageWhenEndIsInView() = runTest {
        val gate0 = CompletableDeferred<Unit>()
        val savedShort = all.take(40)
        val m = savedModel(
            source = { _, _, start, limit ->
                starts += start
                if (start == 0) gate0.await()
                ItemsResult(all.drop(start).take(limit), all.size, start)
            },
            saved = savedOf(savedShort),
        )
        runCurrent()
        assertTrue(m.state.value.endReached)
        m.loadMoreIfNeeded(lastVisibleIndex = 39)
        gate0.complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 50), starts)
        assertEquals(100, m.state.value.items.size)
    }

    @Test
    fun watchedItemDuringSavedFirstRefreshIsNotOverwritten() = runTest {
        val gate0 = CompletableDeferred<Unit>()
        val m = savedModel(
            source = { _, _, start, limit -> gate0.await(); ItemsResult(all.drop(start).take(limit), all.size, start) },
            saved = savedOf(all),
        )
        runCurrent()
        changes.record(listOf("m3"))
        positions = mapOf("m3" to 420_000_000L)
        m.onShown()
        runCurrent()
        assertEquals(emptyList(), byIdRequests) // waits for the in-flight page 0
        gate0.complete(Unit)
        runCurrent()
        assertEquals(listOf(listOf("m3")), byIdRequests)
        assertEquals(420_000_000L, m.state.value.items[3].userData?.playbackPositionTicks)
    }

    @Test
    fun failedSwipeWhileInitialLoadHangsStopsTheHangingLoad() = runTest {
        val m = savedModel(
            source = { _, _, _, _ -> awaitCancellation() },
            saved = { _, _, _, _ -> null },
            checkServer = { false },
        )
        runCurrent()
        assertTrue(m.state.value.loadingMore)
        m.refresh()
        runCurrent()
        assertEquals(false, m.state.value.loadingMore)
        assertEquals("Can't reach the server", m.state.value.error)
    }

    @Test
    fun failedSwipeWhileSavedRefreshHangsKeepsSavedListAndRetriesWhenServerIsBack() = runTest {
        var hangs = true
        val savedItems = (0 until 50).map { movie("m$it", "Saved $it") }
        val freshItems = (0 until 50).map { movie("m$it", "Fresh $it") }
        val m = savedModel(
            source = { _, _, start, limit ->
                if (hangs) awaitCancellation()
                ItemsResult(freshItems.drop(start).take(limit), freshItems.size, start)
            },
            saved = savedOf(savedItems),
            checkServer = { false },
        )
        runCurrent()
        m.refresh()
        runCurrent()
        assertEquals(savedItems, m.state.value.items)
        assertNull(m.state.value.error)
        hangs = false
        m.onServerBack()
        runCurrent()
        assertEquals(freshItems, m.state.value.items)
    }

    @Test
    fun offlineGroupShowsWithSavedPagesWhileServerHangs() = runTest {
        val available = MutableStateFlow(listOf(all[110]))
        val m = savedModel(
            source = { _, _, _, _ -> awaitCancellation() },
            saved = savedOf(all),
            available = available,
        )
        runCurrent()
        val groups = m.state.value.groups()
        assertEquals(listOf("m110"), groups.available.map { it.id })
        assertEquals(all.take(50), groups.rest)
        assertNull(m.state.value.error)
    }
}

package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.HomeSource
import dev.jellyfinrust.client.data.LatestRow
import dev.jellyfinrust.client.data.SavedLibrary
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.components.Loadable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import dev.jellyfinrust.client.playback.RemotePlayback
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HomeModelTest {
    @Test
    fun loadingThenReady() = runTest {
        val data = HomeData(listOf(movie("m1")), emptyList())
        val model = HomeModel(HomeSource { data }, StandardTestDispatcher(testScheduler))
        assertIs<Loadable.Opening>(model.state.value) // is there a saved copy?
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    @Test
    fun reloadAlsoRetriesTheSidebar() = runTest {
        var retries = 0
        val model = HomeModel(HomeSource { HomeData(emptyList(), emptyList()) }, StandardTestDispatcher(testScheduler)) { retries++ }
        runCurrent()
        model.reload()
        assertEquals(1, retries)
    }

    @Test
    fun failureThenRetry() = runTest {
        var fail = true
        val data = HomeData(emptyList(), emptyList())
        val model = HomeModel(HomeSource { if (fail) throw ApiException.Network(IOException("x")) else data }, StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(Loadable.Failed("Can't reach the server"), model.state.value)
        fail = false
        model.reload()
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    @Test
    fun comingBackRefreshesQuietlyAfterPendingReports() = runTest {
        var resume = listOf(movie("m1", positionTicks = 0))
        var fetches = 0
        val stopReported = CompletableDeferred<Unit>()
        val model = HomeModel(
            HomeSource { fetches++; HomeData(resume, emptyList()) }, StandardTestDispatcher(testScheduler),
            beforeRefresh = { stopReported.await() },
        )
        model.onShown() // the first showing is the initial load
        runCurrent()
        resume = listOf(movie("m1", positionTicks = 300_000_000)) // watched for 30 s in the player
        model.onShown()
        runCurrent()
        assertEquals(1, fetches) // waits for the stop report
        assertIs<Loadable.Ready<*>>(model.state.value) // no spinner meanwhile
        stopReported.complete(Unit)
        runCurrent()
        assertEquals(300_000_000, (model.state.value as Loadable.Ready).value.resume.single().userData!!.playbackPositionTicks)
    }

    @Test
    fun comingBackToAFailedHomeAlsoWaitsForPendingReports() = runTest {
        var fail = true
        var fetches = 0
        val data = HomeData(listOf(movie("m1")), emptyList())
        val stopReported = CompletableDeferred<Unit>()
        val model = HomeModel(
            HomeSource { fetches++; if (fail) throw ApiException.Network(IOException("x")) else data },
            StandardTestDispatcher(testScheduler),
            beforeRefresh = { stopReported.await() },
        )
        model.onShown()
        runCurrent()
        fail = false
        model.onShown()
        runCurrent()
        assertEquals(1, fetches)
        stopReported.complete(Unit)
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    @Test
    fun failedRefreshKeepsTheRows() = runTest {
        var fail = false
        val data = HomeData(listOf(movie("m1")), emptyList())
        val model = HomeModel(HomeSource { if (fail) throw ApiException.Network(IOException("x")) else data }, StandardTestDispatcher(testScheduler))
        model.onShown()
        runCurrent()
        fail = true
        model.onShown()
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    @Test
    fun aFailedHomeLoadsAgainWhenTheServerIsBack() = runTest {
        var fail = true
        val data = HomeData(listOf(movie("m1")), emptyList())
        val model = HomeModel(HomeSource { if (fail) throw ApiException.Network(IOException("x")) else data }, StandardTestDispatcher(testScheduler))
        runCurrent()
        assertIs<Loadable.Failed>(model.state.value)
        fail = false
        model.onServerBack()
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    @Test
    fun aLoadedHomeIsNotFetchedAgainWhenTheServerIsBack() = runTest {
        var fetches = 0
        val model = HomeModel(HomeSource { fetches++; HomeData(listOf(movie("m1")), emptyList()) }, StandardTestDispatcher(testScheduler))
        runCurrent()
        model.onServerBack()
        runCurrent()
        assertEquals(1, fetches)
    }

    @Test
    fun aLoadInFlightWhenTheServerIsBackLoadsAgainIfItFails() = runTest {
        val data = HomeData(listOf(movie("m1")), emptyList())
        val stale = CompletableDeferred<Unit>()
        var fetches = 0
        val model = HomeModel(
            HomeSource { if (++fetches == 1) { stale.await(); throw ApiException.Network(IOException("x")) } else data },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        model.onServerBack() // the first request still hangs on the dead connection
        runCurrent()
        assertEquals(1, fetches)
        stale.complete(Unit)
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    @Test
    fun aServerThatKeepsComingBackBrokenIsAskedLessAndLess() = runTest {
        var fetches = 0
        var broken = true
        val data = HomeData(listOf(movie("m1")), emptyList())
        lateinit var model: HomeModel
        model = HomeModel(
            // Some of its calls work, so every load reports the server back and then fails.
            HomeSource { fetches++; if (broken) { model.onServerBack(); throw ApiException.Http(500) } else data },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        assertEquals(2, fetches) // the first load and one immediate retry
        advanceTimeBy(60_000)
        assertEquals(5, fetches) // then after 5, 10 and 20 s
        broken = false
        advanceTimeBy(60_000)
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    private val old = HomeData(listOf(movie("m1")), emptyList())
    private val new = HomeData(listOf(movie("m2"), movie("m1")), emptyList())
    private fun savedHome(home: HomeData?) = object : SavedLibrary by SavedLibrary.None {
        override suspend fun home() = home
    }

    private fun TestScope.model(
        source: HomeSource,
        saved: HomeData? = old,
        checkServer: suspend () -> Boolean = { true },
        onReload: () -> Unit = {},
    ) = HomeModel(source, StandardTestDispatcher(testScheduler), saved = savedHome(saved), checkServer = checkServer, onReload = onReload)

    @Test
    fun theSavedHomeShowsWhileTheServerHangs() = runTest {
        val model = model(HomeSource { awaitCancellation() })
        runCurrent()
        assertEquals(Loadable.Ready(old), model.state.value)
        assertEquals(0, currentTime)
    }

    @Test
    fun theSavedHomeIsReplacedByTheServersAnswerWithNoLoadingBetween() = runTest {
        val answer = CompletableDeferred<HomeData>()
        val model = model(HomeSource { answer.await() })
        val seen = mutableListOf<Loadable<HomeData>>()
        backgroundScope.launch { model.state.collect { seen += it } }
        runCurrent()
        answer.complete(new)
        runCurrent()
        assertEquals(listOf(Loadable.Ready(old), Loadable.Ready(new)), seen - Loadable.Opening)
    }

    @Test
    fun aFailedBackgroundRefreshKeepsTheSavedHomeAndIsMadeAgainWhenTheServerIsBack() = runTest {
        var fail = true
        val model = model(HomeSource { if (fail) throw ApiException.Network(IOException("x")) else new })
        runCurrent()
        assertEquals(Loadable.Ready(old), model.state.value)
        fail = false
        model.onServerBack()
        runCurrent()
        assertEquals(Loadable.Ready(new), model.state.value)
    }

    @Test
    fun loadingShowsOnlyWithNothingSaved() = runTest {
        val model = model(HomeSource { awaitCancellation() }, saved = null)
        runCurrent()
        assertIs<Loadable.Loading>(model.state.value)
    }

    @Test
    fun aRefreshKeepsTheRowsUntilTheAnswerAndThenEnds() = runTest {
        var answer = CompletableDeferred(old)
        var reloads = 0
        val model = model(HomeSource { answer.await() }, onReload = { reloads++ })
        runCurrent()
        answer = CompletableDeferred()
        model.refresh()
        runCurrent()
        assertTrue(model.refreshing.value)
        assertEquals(Loadable.Ready(old), model.state.value)
        assertEquals(1, reloads) // the sidebar too
        answer.complete(new)
        runCurrent()
        assertFalse(model.refreshing.value)
        assertEquals(Loadable.Ready(new), model.state.value)
    }

    @Test
    fun aRefreshWhileOfflineChecksTheServerAndEndsWithoutAskingForMore() = runTest {
        var fetches = 0
        var checks = 0
        val model = model(HomeSource { fetches++; throw ApiException.Network(IOException("x")) }, checkServer = { checks++; false })
        runCurrent()
        model.refresh()
        runCurrent()
        assertEquals(1, checks)
        assertEquals(1, fetches) // the first load's
        assertFalse(model.refreshing.value)
        assertEquals(Loadable.Ready(old), model.state.value)
    }

    @Test
    fun aRefreshThatFailsAfterTheCheckEnds() = runTest {
        var fail = false
        val model = model(HomeSource { if (fail) throw ApiException.Http(500) else new })
        runCurrent()
        fail = true
        model.refresh()
        runCurrent()
        assertFalse(model.refreshing.value)
        assertEquals(Loadable.Ready(new), model.state.value)
    }

    @Test
    fun aRefreshReplacedByAnotherLoadEnds() = runTest {
        val model = model(HomeSource { new }, checkServer = { awaitCancellation() })
        runCurrent()
        model.refresh() // replaced before it even started
        model.reload()
        runCurrent()
        assertFalse(model.refreshing.value)
        model.refresh()
        runCurrent()
        assertTrue(model.refreshing.value)
        model.reload()
        runCurrent()
        assertFalse(model.refreshing.value)
    }

    @Test
    fun aRefreshTakesTheHungLoadsPlace() = runTest {
        var hung = 0
        var calls = 0
        val model = model(HomeSource { if (++calls == 1) try { awaitCancellation() } finally { hung++ } else new })
        runCurrent()
        model.refresh()
        runCurrent()
        assertEquals(1, hung)
        assertEquals(Loadable.Ready(new), model.state.value)
    }

    @Test
    fun aServerThatMovedIsSaidInPlaceOfTheSavedHome() = runTest {
        val model = model(HomeSource { throw ApiException.ServerMoved("http://new") })
        runCurrent()
        assertTrue((model.state.value as Loadable.Failed).message.contains("http://new"))
    }

    @Test
    fun aProxysNotFoundForAServerThatIsDownKeepsTheSavedHome() = runTest {
        val model = model(HomeSource { throw ApiException.NotFound() }, checkServer = { false })
        runCurrent()
        assertEquals(Loadable.Ready(old), model.state.value)
    }

    private fun playback(id: String) = RemotePlayback("s-$id", "tv", "TV", movie(id), 0, false, null, null, null, null)

    @Test
    fun whatPlaysElsewhereIsAskedForOnlyWhileItIsWatched() = runTest {
        var asked = 0
        var fail = false
        val model = HomeModel(
            HomeSource { HomeData(emptyList(), emptyList()) }, StandardTestDispatcher(testScheduler),
            playingElsewhere = { asked++; if (fail) throw ApiException.Network(IOException("x")) else listOf(playback("m$asked")) },
        )
        advanceTimeBy(60_000)
        assertEquals(0, asked)

        val watching = launch { model.watchElsewhere() }
        runCurrent()
        assertEquals("m1", model.elsewhere.value.single().item.id)
        advanceTimeBy(10_001)
        assertEquals("m2", model.elsewhere.value.single().item.id)
        fail = true
        advanceTimeBy(10_000)
        assertEquals(emptyList(), model.elsewhere.value) // the server is away
        fail = false
        advanceTimeBy(10_000)
        assertEquals("m4", model.elsewhere.value.single().item.id)

        watching.cancel() // the screen is left
        runCurrent()
        assertEquals(emptyList(), model.elsewhere.value)
        advanceTimeBy(60_000)
        assertEquals(4, asked)
    }

    @Test
    fun offlineNothingIsOfferedNorAskedForAndARefreshAsksAtOnce() = runTest {
        var asked = 0
        val offline = MutableStateFlow(false)
        val model = HomeModel(
            HomeSource { old }, StandardTestDispatcher(testScheduler),
            playingElsewhere = { asked++; listOf(playback("m$asked")) }, offline = offline,
        )
        val watching = launch { model.watchElsewhere() }
        runCurrent()
        assertEquals("m1", model.elsewhere.value.single().item.id)

        offline.value = true
        runCurrent()
        assertEquals(emptyList(), model.elsewhere.value) // with the offline strip, not up to ten seconds later
        advanceTimeBy(60_000)
        assertEquals(1, asked)

        offline.value = false
        runCurrent()
        assertEquals("m2", model.elsewhere.value.single().item.id)

        advanceTimeBy(3_000)
        model.refresh() // swiped down
        runCurrent()
        assertEquals("m3", model.elsewhere.value.single().item.id)
        advanceTimeBy(9_000)
        assertEquals(3, asked) // the next one is ten seconds after that
        watching.cancel()
    }

    /** What the server tells by itself, and how often it is asked. */
    private inner class Told(scheduler: TestCoroutineScheduler) {
        val messages = Channel<List<RemotePlayback>?>(Channel.UNLIMITED)
        var connections = 0
        var connected = false
        var asked = 0
        var fail = false
        val offline = MutableStateFlow(false)
        val model = HomeModel(
            HomeSource { old }, StandardTestDispatcher(scheduler),
            playingElsewhere = { asked++; if (fail) throw ApiException.Network(IOException("x")) else listOf(playback("asked$asked")) },
            elsewhereChanges = flow {
                connections++
                connected = true
                try { for (m in messages) emit(m) } finally { connected = false }
            },
            offline = offline,
        )
        fun ids() = model.elsewhere.value.map { it.item.id }
    }

    @Test
    fun whatTheServerTellsIsShownAndItIsNotAsked() = runTest {
        val told = Told(testScheduler)
        val watching = launch { told.model.watchElsewhere() }
        runCurrent()
        told.messages.send(listOf(playback("m1")))
        runCurrent()
        assertEquals(listOf("m1"), told.ids())
        advanceTimeBy(120_000)
        assertEquals(listOf("m1"), told.ids()) // silence: nothing has changed
        told.messages.send(emptyList())
        runCurrent()
        assertEquals(emptyList(), told.ids())
        assertEquals(0, told.asked)
        watching.cancel()
        runCurrent()
        assertEquals(false, told.connected)
    }

    @Test
    fun aServerThatTellsNothingIsAskedUntilItDoes() = runTest {
        val told = Told(testScheduler)
        var watching = launch { told.model.watchElsewhere() }
        advanceTimeBy(2_999)
        assertEquals(0, told.asked)
        advanceTimeBy(20_002)
        assertEquals(3, told.asked)
        watching.cancel()

        watching = launch { told.model.watchElsewhere() } // back on the screen: known by now, and asked at once
        runCurrent()
        assertEquals(4, told.asked)
        told.messages.send(listOf(playback("m1")))
        advanceTimeBy(60_000)
        assertEquals(4, told.asked)
        assertEquals(listOf("m1"), told.ids())
        watching.cancel()
    }

    @Test
    fun aLostConnectionIsBridgedByAskingWhenItLasts() = runTest {
        val told = Told(testScheduler)
        val watching = launch { told.model.watchElsewhere() }
        told.messages.send(listOf(playback("m1")))
        runCurrent()
        told.messages.send(null)
        advanceTimeBy(2_000)
        assertEquals(listOf("m1"), told.ids())
        told.messages.send(listOf(playback("m2"))) // connected again
        advanceTimeBy(30_000)
        assertEquals(listOf("m2"), told.ids())
        assertEquals(0, told.asked)

        told.messages.send(null)
        advanceTimeBy(2_000)
        told.messages.send(null) // the next attempt fails too, which doesn't put the asking off
        advanceTimeBy(1_001)
        assertEquals(1, told.asked)
        assertEquals(listOf("asked1"), told.ids())
        advanceTimeBy(10_000)
        assertEquals(2, told.asked)
        told.messages.send(listOf(playback("m3")))
        advanceTimeBy(60_000)
        assertEquals(2, told.asked)
        assertEquals(listOf("m3"), told.ids())
        watching.cancel()
    }

    @Test
    fun offlineTheConnectionIsClosed() = runTest {
        val told = Told(testScheduler)
        val watching = launch { told.model.watchElsewhere() }
        told.messages.send(listOf(playback("m1")))
        runCurrent()
        told.offline.value = true
        runCurrent()
        assertEquals(false, told.connected)
        assertEquals(emptyList(), told.ids())
        advanceTimeBy(60_000)
        assertEquals(0, told.asked)
        told.offline.value = false
        runCurrent()
        assertEquals(2, told.connections)
        watching.cancel()
    }

    @Test
    fun aRefreshAsksOnceAlsoWhileTheServerTells() = runTest {
        val told = Told(testScheduler)
        val watching = launch { told.model.watchElsewhere() }
        told.messages.send(listOf(playback("m1")))
        runCurrent()
        told.model.refresh()
        advanceTimeBy(60_000)
        assertEquals(1, told.asked)
        assertEquals(listOf("asked1"), told.ids())
        assertEquals(1, told.connections)
        told.fail = true
        told.model.refresh()
        runCurrent()
        assertEquals(2, told.asked)
        assertEquals(listOf("asked1"), told.ids())
        watching.cancel()
    }

    @Test
    fun theScreenHearsOnlyOfWhatItShows() = runTest {
        val told = Told(testScheduler)
        val watching = launch { told.model.watchElsewhere() }
        var changes = 0
        val seen = launch { told.model.elsewhere.collect { changes++ } }
        val a = playback("a")
        val b = playback("b")
        told.messages.send(listOf(a, b))
        runCurrent()
        assertEquals(2, changes) // empty, then these
        // Ten seconds later, and listed the other way round: the one that reported last is first.
        told.messages.send(listOf(b.copy(positionMs = 10_000, reportedAt = "t1"), a))
        runCurrent()
        assertEquals(2, changes)
        assertEquals(10_000, told.model.latest(b).positionMs) // what is continued has it
        told.messages.send(listOf(b.copy(paused = true), a))
        runCurrent()
        assertEquals(listOf("a" to false, "b" to true), told.model.elsewhere.value.map { it.item.id to it.paused })
        told.messages.send(listOf(playback("c"), b, a))
        runCurrent()
        assertEquals(listOf("c", "a", "b"), told.ids())
        seen.cancel()
        watching.cancel()
    }
}

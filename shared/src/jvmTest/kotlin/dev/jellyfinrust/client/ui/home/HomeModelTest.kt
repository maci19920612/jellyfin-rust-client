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
}

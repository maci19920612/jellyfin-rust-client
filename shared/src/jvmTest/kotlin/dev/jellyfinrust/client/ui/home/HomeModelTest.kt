package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.HomeSource
import dev.jellyfinrust.client.data.LatestRow
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.components.Loadable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class HomeModelTest {
    @Test
    fun loadingThenReady() = runTest {
        val data = HomeData(listOf(movie("m1")), emptyList())
        val model = HomeModel(HomeSource { data }, StandardTestDispatcher(testScheduler))
        assertIs<Loadable.Loading>(model.state.value)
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
}

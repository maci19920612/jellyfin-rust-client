package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.playback.WatchStateChanges
import dev.jellyfinrust.client.data.SeriesSource
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.ui.components.Loadable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsModelTest {
    private val seasons = listOf(
        BaseItemDto(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1),
        BaseItemDto(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
    )
    private var failEpisodes = false
    private val source = object : SeriesSource {
        override suspend fun item(id: String) = series(id, "Test Show")
        override suspend fun seasons(seriesId: String) = seasons
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
            if (failEpisodes) throw ApiException.Network(IOException("x"))
            val all = if (seasonId == "season-1") listOf(episode("e1", number = 1), episode("e2", number = 2)) else listOf(episode("e3", season = 2))
            return pageOf(all, startIndex, limit)
        }
    }

    @Test
    fun movieLoads() = runTest {
        val m = MovieDetailsModel(ItemSource { movie(it, "Test Movie") }, "m1", StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals("Test Movie", (m.state.value as Loadable.Ready).value.name)
    }

    @Test
    fun movieRefreshesQuietlyWhenShownAgain() = runTest {
        var position = 0L
        val m = MovieDetailsModel(ItemSource { movie(it, positionTicks = position) }, "m1", StandardTestDispatcher(testScheduler))
        m.onShown() // the first showing is the initial load
        runCurrent()
        assertEquals(0, (m.state.value as Loadable.Ready).value.userData!!.playbackPositionTicks)
        position = 300_000_000 // watched for 30 s in the player
        m.onShown()
        assertIs<Loadable.Ready<*>>(m.state.value) // no spinner while it reloads
        runCurrent()
        assertEquals(300_000_000, (m.state.value as Loadable.Ready).value.userData!!.playbackPositionTicks)
    }

    @Test
    fun refreshWaitsForPendingPlaybackReports() = runTest {
        var position = 0L
        var fetches = 0
        val stopReported = CompletableDeferred<Unit>()
        val m = MovieDetailsModel(
            ItemSource { fetches++; movie(it, positionTicks = position) }, "m1", StandardTestDispatcher(testScheduler),
            beforeRefresh = { stopReported.await() },
        )
        m.onShown()
        runCurrent()
        position = 300_000_000 // the server has it only once the stop report is handled
        m.onShown()
        runCurrent()
        assertEquals(1, fetches)
        stopReported.complete(Unit)
        runCurrent()
        assertEquals(2, fetches)
        assertEquals(300_000_000, (m.state.value as Loadable.Ready).value.userData!!.playbackPositionTicks)
    }

    @Test
    fun aReloadWinsOverAnOlderQuietRefresh() = runTest {
        var calls = 0
        val slowRefresh = CompletableDeferred<Unit>()
        val m = MovieDetailsModel(
            ItemSource { calls++; val n = calls; if (n == 2) slowRefresh.await(); movie(it, "v$n") },
            "m1", StandardTestDispatcher(testScheduler),
        )
        m.onShown()
        runCurrent() // v1
        m.onShown() // the quiet refresh (call 2) hangs on the network
        runCurrent()
        m.reload() // the user retries: call 3
        runCurrent()
        slowRefresh.complete(Unit)
        runCurrent()
        assertEquals("v3", (m.state.value as Loadable.Ready).value.name)
    }

    @Test
    fun comingBackToAFailedPageAlsoWaitsForPendingReports() = runTest {
        var fail = true
        var fetches = 0
        val stopReported = CompletableDeferred<Unit>()
        val m = MovieDetailsModel(
            ItemSource { fetches++; if (fail) throw ApiException.Network(IOException("x")) else movie(it, "Test Movie") },
            "m1", StandardTestDispatcher(testScheduler),
            beforeRefresh = { stopReported.await() },
        )
        m.onShown()
        runCurrent()
        assertIs<Loadable.Failed>(m.state.value)
        fail = false
        m.onShown()
        runCurrent()
        assertEquals(1, fetches)
        stopReported.complete(Unit)
        runCurrent()
        assertEquals("Test Movie", (m.state.value as Loadable.Ready).value.name)
    }

    @Test
    fun failedRefreshKeepsTheItem() = runTest {
        var fail = false
        val m = MovieDetailsModel(
            ItemSource { if (fail) throw ApiException.Network(IOException("x")) else movie(it, "Test Movie") },
            "m1", StandardTestDispatcher(testScheduler),
        )
        m.onShown()
        runCurrent()
        fail = true
        m.onShown()
        runCurrent()
        assertEquals("Test Movie", (m.state.value as Loadable.Ready).value.name)
    }

    @Test
    fun seriesSelectsFirstSeasonAndLoadsEpisodes() = runTest {
        val m = SeriesDetailsModel(source, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        val data = (m.state.value as Loadable.Ready).value
        assertEquals("season-1", data.selectedSeasonId)
        assertEquals(listOf("e1", "e2"), (data.episodes as Loadable.Ready).value.map { it.id })
    }

    @Test
    fun openingASeasonSelectsIt() = runTest {
        val m = SeriesDetailsModel(source, "s1", StandardTestDispatcher(testScheduler), initialSeasonId = "season-2")
        runCurrent()
        val data = (m.state.value as Loadable.Ready).value
        assertEquals("season-2", data.selectedSeasonId)
        assertEquals(listOf("e3"), (data.episodes as Loadable.Ready).value.map { it.id })
    }

    @Test
    fun unknownSeasonFallsBackToTheFirst() = runTest {
        val m = SeriesDetailsModel(source, "s1", StandardTestDispatcher(testScheduler), initialSeasonId = "gone")
        runCurrent()
        assertEquals("season-1", (m.state.value as Loadable.Ready).value.selectedSeasonId)
    }

    @Test
    fun seriesWithoutSeasonsShowsAllItsEpisodes() = runTest {
        val flat = object : SeriesSource {
            override suspend fun item(id: String) = series(id, "Flat Show")
            override suspend fun seasons(seriesId: String) = emptyList<BaseItemDto>()
            override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
                pageOf(if (seasonId == null) listOf(episode("e1"), episode("e2", number = 2)) else emptyList(), startIndex, limit)
        }
        val m = SeriesDetailsModel(flat, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        val data = (m.state.value as Loadable.Ready).value
        assertEquals(null, data.selectedSeasonId)
        assertEquals(listOf("e1", "e2"), (data.episodes as Loadable.Ready).value.map { it.id })
    }

    @Test
    fun longSeasonIsLoadedAPageAtATime() = runTest {
        val all = (1..250).map { episode("e$it", number = it) }
        val starts = mutableListOf<Int>()
        val long = object : SeriesSource {
            override suspend fun item(id: String) = series(id)
            override suspend fun seasons(seriesId: String) = seasons.take(1)
            override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                starts += startIndex
                return pageOf(all, startIndex, limit)
            }
        }
        val m = SeriesDetailsModel(long, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        fun data() = (m.state.value as Loadable.Ready).value
        assertEquals(100, (data().episodes as Loadable.Ready).value.size)
        assertEquals(true, data().moreEpisodes)
        repeat(4) { m.loadMoreEpisodes(); runCurrent() }
        assertEquals(250, (data().episodes as Loadable.Ready).value.size)
        assertEquals(false, data().moreEpisodes)
        assertEquals(listOf(0, 100, 200), starts)
    }

    @Test
    fun episodePageOfOnlyRepeatsFetchesTheNextOne() = runTest {
        val all = (1..300).map { episode("e$it", number = it) }
        val starts = mutableListOf<Int>()
        val shifting = object : SeriesSource {
            override suspend fun item(id: String) = series(id)
            override suspend fun seasons(seriesId: String) = seasons.take(1)
            override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                starts += startIndex
                return pageOf(all, if (startIndex == 100) 0 else startIndex, limit).copy(totalRecordCount = all.size)
            }
        }
        val m = SeriesDetailsModel(shifting, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.loadMoreEpisodes()
        runCurrent()
        assertEquals(listOf(0, 100, 200), starts)
        assertEquals(200, ((m.state.value as Loadable.Ready).value.episodes as Loadable.Ready).value.size)
    }

    @Test
    fun episodeServerThatIgnoresStartIndexDoesNotLoopForever() = runTest {
        val all = (1..300).map { episode("e$it", number = it) }
        var requests = 0
        val stuck = object : SeriesSource {
            override suspend fun item(id: String) = series(id)
            override suspend fun seasons(seriesId: String) = seasons.take(1)
            override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                requests++
                return ItemsResult(all.take(limit), null, startIndex)
            }
        }
        val m = SeriesDetailsModel(stuck, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.loadMoreEpisodes()
        runCurrent()
        assertTrue(requests <= 4, "requests $requests")
        assertEquals(false, (m.state.value as Loadable.Ready).value.moreEpisodes)
    }

    @Test
    fun aSeasonListedTwiceIsShownOnce() = runTest {
        val twice = object : SeriesSource by source {
            override suspend fun seasons(seriesId: String) = seasons + seasons.first()
        }
        val m = SeriesDetailsModel(twice, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(listOf("season-1", "season-2"), (m.state.value as Loadable.Ready).value.seasons.map { it.id })
    }

    @Test
    fun selectSeasonReloadsEpisodes() = runTest {
        val m = SeriesDetailsModel(source, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.selectSeason("season-2")
        runCurrent()
        val data = (m.state.value as Loadable.Ready).value
        assertEquals("season-2", data.selectedSeasonId)
        assertEquals(listOf("e3"), (data.episodes as Loadable.Ready).value.map { it.id })
    }

    @Test
    fun seriesReloadCancelsTheEarlierLoad() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val slowFirst = object : SeriesSource by source {
            override suspend fun item(id: String): BaseItemDto {
                calls++
                return if (calls == 1) { gate.await(); series(id, "Old") } else series(id, "New")
            }
        }
        val m = SeriesDetailsModel(slowFirst, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.reload()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals("New", (m.state.value as Loadable.Ready).value.series.name)
    }

    @Test
    fun movieReloadCancelsTheEarlierLoad() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val m = MovieDetailsModel(
            ItemSource { id -> calls++; if (calls == 1) { gate.await(); movie(id, "Old") } else movie(id, "New") },
            "m1", StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        m.reload()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals("New", (m.state.value as Loadable.Ready).value.name)
    }

    @Test
    fun episodeFailureShowsRetry() = runTest {
        failEpisodes = true
        val m = SeriesDetailsModel(source, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        assertIs<Loadable.Failed>((m.state.value as Loadable.Ready).value.episodes)
        failEpisodes = false
        m.selectSeason("season-1")
        runCurrent()
        assertIs<Loadable.Ready<*>>((m.state.value as Loadable.Ready).value.episodes)
    }

    private val changes = WatchStateChanges()
    private val byIdRequests = mutableListOf<List<String>>()
    private var byIdFails = false
    private val waited = mutableListOf<String>()
    private val byIds = ItemsByIdSource { ids ->
        byIdRequests += ids
        if (byIdFails) throw ApiException.Network(IOException("x"))
        // As a library page has them: no overview, but the new watch state.
        ids.map { BaseItemDto(id = it, name = "x", userData = UserItemDataDto(playbackPositionTicks = 50_000_000, played = it == "e2")) }
    }

    private fun kotlinx.coroutines.test.TestScope.refreshing() = SeriesDetailsModel(
        source, "s1", StandardTestDispatcher(testScheduler),
        beforeRefresh = { waited += "reports" }, changes = changes, byIds = byIds,
    )

    private fun SeriesDetailsModel.episodes() = ((state.value as Loadable.Ready).value.episodes as Loadable.Ready).value

    @Test
    fun comingBackFromWatchingNothingMakesNoRequest() = runTest {
        val m = refreshing()
        runCurrent()
        m.onShown()
        runCurrent()
        changes.record(listOf("e3", "s1")) // an episode of another season, not loaded here
        m.onShown()
        runCurrent()
        assertEquals(emptyList(), byIdRequests)
        assertEquals(emptyList(), waited)
    }

    @Test
    fun aWatchedEpisodeIsFetchedAloneAndSwappedInPlaceKeepingItsDetails() = runTest {
        val m = refreshing()
        runCurrent()
        val e2Before = m.episodes()[1]
        changes.record(listOf("e1", "s1"))
        m.onShown()
        runCurrent()
        assertEquals(listOf("reports"), waited)
        assertEquals(setOf("e1", "s1"), byIdRequests.single().toSet()) // the episode and its series; not e2
        val now = m.episodes()
        assertEquals(listOf("e1", "e2"), now.map { it.id })
        assertEquals(50_000_000L, now[0].userData?.playbackPositionTicks)
        assertEquals("Episode e1", now[0].name) // only the watch state is taken over
        assertEquals(50_000_000L, (m.state.value as Loadable.Ready).value.series.userData?.playbackPositionTicks)
        assertTrue(now[1] === e2Before)
        m.onShown()
        runCurrent()
        assertEquals(1, byIdRequests.size) // nothing new since
    }

    @Test
    fun aRefreshWhileAPageIsLoadingIsNotLostWhenThePageArrives() = runTest {
        val all = (1..150).map { episode("e$it", number = it) }
        val page2 = CompletableDeferred<Unit>()
        val long = object : SeriesSource {
            override suspend fun item(id: String) = series(id)
            override suspend fun seasons(seriesId: String) = seasons.take(1)
            override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                if (startIndex > 0) page2.await()
                return pageOf(all, startIndex, limit)
            }
        }
        val m = SeriesDetailsModel(long, "s1", StandardTestDispatcher(testScheduler), beforeRefresh = { waited += "reports" }, changes = changes, byIds = byIds)
        runCurrent()
        m.loadMoreEpisodes() // page 2 is on its way, with the list as it was
        runCurrent()
        changes.record(listOf("e1", "s1"))
        m.onShown()
        runCurrent()
        assertEquals(50_000_000L, m.episodes()[0].userData?.playbackPositionTicks)
        page2.complete(Unit)
        runCurrent()
        val now = m.episodes()
        assertEquals(150, now.size)
        assertEquals(50_000_000L, now[0].userData?.playbackPositionTicks) // the fresh copy was not replaced by the page's stale one
        assertEquals("e150", now.last().id)
    }

    @Test
    fun aFailedRefreshKeepsTheListAndTheNextVisitTriesAgain() = runTest {
        val m = refreshing()
        runCurrent()
        changes.record(listOf("e1", "s1"))
        byIdFails = true
        m.onShown()
        runCurrent()
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
        assertEquals(0L, m.episodes()[0].userData?.playbackPositionTicks)
        byIdFails = false
        m.onShown()
        runCurrent()
        assertEquals(50_000_000L, m.episodes()[0].userData?.playbackPositionTicks)
    }

    @Test
    fun aFailedMovieLoadsAgainWhenTheServerIsBack() = runTest {
        var fail = true
        var fetches = 0
        val m = MovieDetailsModel(
            ItemSource { fetches++; if (fail) throw ApiException.Network(IOException("x")) else movie(it, "Test Movie") },
            "m1", StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        assertIs<Loadable.Failed>(m.state.value)
        fail = false
        m.onServerBack()
        runCurrent()
        assertEquals("Test Movie", (m.state.value as Loadable.Ready).value.name)
        m.onServerBack() // loaded: nothing to fetch
        runCurrent()
        assertEquals(2, fetches)
    }

    @Test
    fun aFailedSeriesLoadsAgainWhenTheServerIsBack() = runTest {
        var fail = true
        val flaky = object : SeriesSource by source {
            override suspend fun item(id: String) = if (fail) throw ApiException.Network(IOException("x")) else source.item(id)
        }
        val m = SeriesDetailsModel(flaky, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        assertIs<Loadable.Failed>(m.state.value)
        fail = false
        m.onServerBack()
        runCurrent()
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
    }

    @Test
    fun onlyTheFailedEpisodesLoadAgainWhenTheServerIsBack() = runTest {
        failEpisodes = true
        val m = SeriesDetailsModel(source, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.selectSeason("season-2")
        runCurrent()
        assertIs<Loadable.Failed>((m.state.value as Loadable.Ready).value.episodes)
        failEpisodes = false
        m.onServerBack()
        assertIs<Loadable.Ready<*>>(m.state.value) // the header and the season chips stay
        runCurrent()
        assertEquals(listOf("e3"), m.episodes().map { it.id })
    }

    @Test
    fun aFailedNextPageOfEpisodesLoadsAgainWhenTheServerIsBack() = runTest {
        var fail = false
        val all = (1..150).map { episode("e$it", number = it) }
        val long = object : SeriesSource by source {
            override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
                if (fail) throw ApiException.Network(IOException("x")) else pageOf(all, startIndex, limit)
        }
        val m = SeriesDetailsModel(long, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        fail = true
        m.loadMoreEpisodes()
        runCurrent()
        assertEquals("Can't reach the server", (m.state.value as Loadable.Ready).value.moreEpisodesError)
        fail = false
        m.onServerBack()
        runCurrent()
        assertEquals(150, m.episodes().size)
    }

    @Test
    fun aMovieInFlightWhenTheServerIsBackLoadsAgainIfItFails() = runTest {
        val stale = CompletableDeferred<Unit>()
        var calls = 0
        val m = MovieDetailsModel(
            ItemSource { if (++calls == 1) { stale.await(); throw ApiException.Network(IOException("x")) } else movie(it, "Test Movie") },
            "m1", StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        m.onServerBack()
        runCurrent()
        stale.complete(Unit)
        runCurrent()
        assertEquals("Test Movie", (m.state.value as Loadable.Ready).value.name)
    }

    /** Fails the [failing]th page request, once [stale] completes. */
    private fun pagesWithAStaleOne(failing: Int, stale: CompletableDeferred<Unit>) = object : SeriesSource by source {
        private val all = (1..150).map { episode("e$it", number = it) }
        private var calls = 0
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
            if (++calls == failing) { stale.await(); throw ApiException.Network(IOException("x")) }
            return pageOf(all, startIndex, limit)
        }
    }

    @Test
    fun episodesInFlightWhenTheServerIsBackLoadAgainIfTheyFail() = runTest {
        val stale = CompletableDeferred<Unit>()
        val m = SeriesDetailsModel(pagesWithAStaleOne(1, stale), "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.onServerBack()
        runCurrent()
        stale.complete(Unit)
        runCurrent()
        assertEquals(100, m.episodes().size)
    }

    @Test
    fun aNextPageInFlightWhenTheServerIsBackLoadsAgainIfItFails() = runTest {
        val stale = CompletableDeferred<Unit>()
        val m = SeriesDetailsModel(pagesWithAStaleOne(2, stale), "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.loadMoreEpisodes()
        runCurrent()
        m.onServerBack()
        runCurrent()
        stale.complete(Unit)
        runCurrent()
        assertEquals(150, m.episodes().size)
    }

    @Test
    fun aLoadedSeriesFetchesNothingWhenTheServerIsBack() = runTest {
        var fetches = 0
        val counting = object : SeriesSource by source {
            override suspend fun item(id: String) = source.item(id).also { fetches++ }
            override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
                source.episodePage(seriesId, seasonId, startIndex, limit).also { fetches++ }
        }
        val m = SeriesDetailsModel(counting, "s1", StandardTestDispatcher(testScheduler))
        runCurrent()
        m.onServerBack()
        runCurrent()
        assertEquals(2, fetches) // the first load's
    }
}

private fun pageOf(all: List<BaseItemDto>, start: Int, limit: Int) = ItemsResult(all.drop(start).take(limit), all.size, start)

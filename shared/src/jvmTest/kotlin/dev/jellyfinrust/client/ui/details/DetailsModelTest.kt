package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.playback.WatchStateChanges
import dev.jellyfinrust.client.data.SavedLibrary
import dev.jellyfinrust.client.data.SeriesSource
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.ui.components.Loadable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

    /** What is saved: older copies of what [source] answers. */
    private inner class Saved(
        private val seasons: List<BaseItemDto>? = this@DetailsModelTest.seasons,
        private val episodes: List<BaseItemDto>? = listOf(episode("e1", name = "Saved")),
    ) : SavedLibrary by SavedLibrary.None {
        override suspend fun item(id: String) = series(id, "Saved Show")
        override suspend fun seasons(seriesId: String) = seasons
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) = episodes?.let { pageOf(it, startIndex, limit) }
    }

    private object Hanging : SeriesSource {
        override suspend fun item(id: String): BaseItemDto = awaitCancellation()
        override suspend fun seasons(seriesId: String): List<BaseItemDto> = awaitCancellation()
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult = awaitCancellation()
    }

    /** Answers as [source] once [up], and fails before. */
    private inner class Flaky(var up: Boolean = false) : SeriesSource {
        var calls = 0
        private fun check() { calls++; if (!up) throw ApiException.Network(IOException("x")) }
        override suspend fun item(id: String): BaseItemDto { check(); return source.item(id) }
        override suspend fun seasons(seriesId: String): List<BaseItemDto> { check(); return source.seasons(seriesId) }
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
            check()
            return source.episodePage(seriesId, seasonId, startIndex, limit)
        }
    }

    private fun TestScope.seriesModel(
        source: SeriesSource, saved: SavedLibrary, seasonId: String? = null, checkServer: suspend () -> Boolean = { true },
    ) = SeriesDetailsModel(source, "s1", StandardTestDispatcher(testScheduler), seasonId, saved = saved, checkServer = checkServer)

    private val SeriesDetailsModel.data get() = (state.value as Loadable.Ready).value

    @Test
    fun theSavedMovieShowsWhileTheServerHangsAndARefreshOfItEnds() = runTest {
        var up = false
        val m = MovieDetailsModel(
            ItemSource { if (up) movie(it, "New") else awaitCancellation() }, "m1", StandardTestDispatcher(testScheduler),
            saved = object : SavedLibrary by SavedLibrary.None { override suspend fun item(id: String) = movie(id, "Saved") },
            checkServer = { up },
        )
        runCurrent()
        assertEquals("Saved", (m.state.value as Loadable.Ready).value.name)
        m.refresh()
        runCurrent()
        assertEquals("Saved", (m.state.value as Loadable.Ready).value.name)
        assertEquals(false, m.refreshing.value)
        up = true
        m.refresh()
        runCurrent()
        assertEquals("New", (m.state.value as Loadable.Ready).value.name)
        assertEquals(false, m.refreshing.value)
    }

    @Test
    fun theSavedSeriesShowsWithItsSeasonsAndEpisodesWhileTheServerHangs() = runTest {
        val m = seriesModel(Hanging, Saved(), seasonId = "season-2")
        runCurrent()
        assertEquals("Saved Show", m.data.series.name)
        assertEquals("season-2", m.data.selectedSeasonId)
        assertEquals(listOf("Saved"), m.episodes().map { it.name })
        m.selectSeason("season-1")
        runCurrent()
        assertEquals("season-1", m.data.selectedSeasonId)
        assertEquals(listOf("Saved"), m.episodes().map { it.name })
    }

    @Test
    fun theSavedSeriesIsReplacedByTheServersAnswerWithNoLoadingBetween() = runTest {
        val answer = CompletableDeferred<Unit>()
        val m = seriesModel(
            object : SeriesSource by source {
                override suspend fun item(id: String): BaseItemDto { answer.await(); return source.item(id) }
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                    answer.await()
                    return source.episodePage(seriesId, seasonId, startIndex, limit)
                }
            },
            Saved(),
        )
        val seen = mutableListOf<Loadable<SeriesData>>()
        backgroundScope.launch { m.state.collect { seen += it } }
        runCurrent()
        assertEquals("Saved Show", m.data.series.name)
        answer.complete(Unit)
        runCurrent()
        assertEquals("Test Show", m.data.series.name)
        assertEquals(listOf("Episode e1", "Episode e2"), m.episodes().map { it.name })
        assertTrue(seen.none { it is Loadable.Loading || (it as? Loadable.Ready)?.value?.episodes is Loadable.Loading }, "$seen")
    }

    @Test
    fun aFailedRefreshOfTheSavedSeriesIsMadeAgainWhenTheServerIsBack() = runTest {
        val flaky = Flaky()
        val m = seriesModel(flaky, Saved())
        runCurrent()
        assertEquals("Saved Show", m.data.series.name)
        assertEquals(listOf("Saved"), m.episodes().map { it.name })
        flaky.up = true
        m.onServerBack()
        runCurrent()
        assertEquals("Test Show", m.data.series.name)
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
    }

    @Test
    fun aSavedSeriesWithoutSavedSeasonsShowsItsHeaderAndTheErrorBelowIt() = runTest {
        val flaky = Flaky()
        val m = seriesModel(flaky, Saved(seasons = null))
        runCurrent()
        assertEquals("Saved Show", m.data.series.name)
        assertIs<Loadable.Failed>(m.data.episodes)
        m.retryEpisodes()
        runCurrent()
        assertIs<Loadable.Failed>(m.data.episodes)
        flaky.up = true
        m.retryEpisodes()
        runCurrent()
        assertEquals("season-1", m.data.selectedSeasonId)
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
    }

    @Test
    fun aSavedSeriesWithoutSavedSeasonsLoadsThemWhenTheServerIsBack() = runTest {
        val flaky = Flaky()
        val m = seriesModel(flaky, Saved(seasons = null))
        runCurrent()
        flaky.up = true
        m.onServerBack()
        runCurrent()
        assertEquals(listOf("season-1", "season-2"), m.data.seasons.map { it.id })
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
    }

    @Test
    fun aSavedSeasonThatIsGoneGivesWayToOneThatIsThere() = runTest {
        val gone = listOf(BaseItemDto(id = "season-0", name = "Gone", type = "Season"))
        val m = seriesModel(source, Saved(seasons = gone))
        runCurrent()
        assertEquals("season-1", m.data.selectedSeasonId)
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
    }

    /** One season of 250 episodes. */
    private inner class LongSeason(private val hangs: Boolean = false) : SeriesSource by source {
        val starts = mutableListOf<Int>()
        override suspend fun seasons(seriesId: String) = seasons.take(1)
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
            starts += startIndex
            if (hangs) awaitCancellation()
            return pageOf((1..250).map { episode("e$it", number = it) }, startIndex, limit)
        }
    }

    /** The first 150 of them, under another name. */
    private fun savedLongSeason() = Saved(seasons.take(1), (1..150).map { episode("e$it", number = it, name = "Saved") })

    @Test
    fun theNextSavedPageComesWithoutWaitingForAServerThatHangs() = runTest {
        val m = seriesModel(LongSeason(hangs = true), savedLongSeason())
        runCurrent()
        assertEquals(100, m.episodes().size)
        m.loadMoreEpisodes()
        runCurrent()
        assertEquals(150, m.episodes().size)
        assertEquals(false, m.data.loadingMoreEpisodes)
    }

    @Test
    fun eachSavedPageIsReplacedWhereItStands() = runTest {
        val server = LongSeason()
        val m = seriesModel(server, savedLongSeason())
        runCurrent()
        m.loadMoreEpisodes()
        runCurrent()
        assertEquals(listOf(0, 100), server.starts)
        assertEquals((1..200).map { "Episode e$it" }, m.episodes().map { it.name })
        assertEquals(true, m.data.moreEpisodes) // though the saved copy ended at 150
        m.loadMoreEpisodes()
        runCurrent()
        assertEquals(250, m.episodes().size)
        assertEquals(false, m.data.moreEpisodes)
    }

    @Test
    fun aRefreshLoadsEveryLoadedPageAgainAndEnds() = runTest {
        val server = LongSeason()
        val m = seriesModel(server, SavedLibrary.None)
        runCurrent()
        m.loadMoreEpisodes()
        runCurrent()
        server.starts.clear()
        val sizes = mutableSetOf<Int>()
        backgroundScope.launch { m.state.collect { sizes += m.episodes().size } }
        m.refresh()
        assertEquals(true, m.refreshing.value)
        runCurrent()
        assertEquals(listOf(0, 100), server.starts)
        assertEquals(setOf(200), sizes) // the list never gets shorter, so the scroll position holds
        assertEquals(false, m.refreshing.value)
    }

    @Test
    fun aRefreshWhileOfflineEndsAndLeavesTheSeriesUntilTheServerIsBack() = runTest {
        val flaky = Flaky()
        var checks = 0
        val m = seriesModel(flaky, Saved(), checkServer = { checks++; false })
        runCurrent()
        val calls = flaky.calls
        m.refresh()
        runCurrent()
        assertEquals(1, checks)
        assertEquals(calls, flaky.calls)
        assertEquals(false, m.refreshing.value)
        assertEquals(listOf("Saved"), m.episodes().map { it.name })
        flaky.up = true
        m.onServerBack()
        runCurrent()
        assertEquals("Test Show", m.data.series.name)
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
    }

    @Test
    fun aRefreshTakesTheHungRequestsPlace() = runTest {
        var up = false
        val m = seriesModel(
            object : SeriesSource by source {
                override suspend fun item(id: String) = if (up) source.item(id) else awaitCancellation()
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
                    if (up) source.episodePage(seriesId, seasonId, startIndex, limit) else awaitCancellation()
            },
            Saved(),
        )
        runCurrent()
        up = true
        m.refresh()
        runCurrent()
        assertEquals("Test Show", m.data.series.name)
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
        assertEquals(false, m.refreshing.value)
    }

    @Test
    fun aWatchedEpisodeKeepsItsNewStateWhenALaterPageComesFromTheSavedCopy() = runTest {
        val m = SeriesDetailsModel(
            LongSeason(), "s1", StandardTestDispatcher(testScheduler), changes = changes, byIds = byIds, saved = savedLongSeason(),
        )
        runCurrent()
        changes.record(listOf("e1", "s1"))
        m.onShown()
        runCurrent()
        m.loadMoreEpisodes()
        runCurrent()
        assertEquals(50_000_000L, m.episodes()[0].userData?.playbackPositionTicks)
        assertEquals(200, m.episodes().size)
    }

    @Test
    fun anAnswerAskedForBeforePlaybackDoesNotUndoTheNewWatchState() = runTest {
        val slow = CompletableDeferred<Unit>()
        val m = SeriesDetailsModel(
            object : SeriesSource by source {
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                    slow.await()
                    return source.episodePage(seriesId, seasonId, startIndex, limit)
                }
            },
            "s1", StandardTestDispatcher(testScheduler), changes = changes, byIds = byIds, saved = Saved(),
        )
        runCurrent()
        changes.record(listOf("e1", "s1"))
        m.onShown()
        runCurrent()
        slow.complete(Unit)
        runCurrent()
        assertEquals("Episode e1", m.episodes()[0].name)
        assertEquals(50_000_000L, m.episodes()[0].userData?.playbackPositionTicks)
    }

    @Test
    fun aSavedMovieTheServerNoLongerHasIsNotShown() = runTest {
        var gone = true
        val m = MovieDetailsModel(
            ItemSource { if (gone) throw ApiException.NotFound() else movie(it, "New") }, "m1", StandardTestDispatcher(testScheduler),
            saved = object : SavedLibrary by SavedLibrary.None { override suspend fun item(id: String) = movie(id, "Saved") },
        )
        runCurrent()
        assertEquals(Loadable.Failed("Not found on the server"), m.state.value)
        gone = false
        m.reload()
        runCurrent()
        assertEquals("New", (m.state.value as Loadable.Ready).value.name)
        gone = true
        m.refresh() // what the server gave stays, as with any failed refresh
        runCurrent()
        assertEquals("New", (m.state.value as Loadable.Ready).value.name)
    }

    @Test
    fun aSavedSeriesTheServerNoLongerHasIsNotShownUntilItIsBack() = runTest {
        var gone = true
        val m = seriesModel(
            object : SeriesSource by source {
                override suspend fun item(id: String) = if (gone) throw ApiException.NotFound() else source.item(id)
            },
            Saved(),
        )
        runCurrent()
        assertEquals(Loadable.Failed("Not found on the server"), m.state.value)
        gone = false
        m.onServerBack()
        runCurrent()
        assertEquals("Test Show", m.data.series.name)
        assertEquals(listOf("e1", "e2"), m.episodes().map { it.id })
    }

    @Test
    fun aRefreshAsksAgainForANextPageThatHangs() = runTest {
        var hangs = false
        val long = LongSeason()
        val m = seriesModel(
            object : SeriesSource by long {
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                    if (hangs) awaitCancellation()
                    return long.episodePage(seriesId, seasonId, startIndex, limit)
                }
            },
            SavedLibrary.None,
        )
        runCurrent()
        hangs = true
        m.loadMoreEpisodes()
        runCurrent()
        assertEquals(true, m.data.loadingMoreEpisodes)
        hangs = false
        m.refresh()
        runCurrent()
        assertEquals(200, m.episodes().size)
        assertEquals(false, m.data.loadingMoreEpisodes)
    }

    @Test
    fun aRefreshThatFindsNoServerTurnsAHangingNextPageIntoRetry() = runTest {
        val long = LongSeason()
        var hangs = false
        val m = seriesModel(
            object : SeriesSource by long {
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                    if (hangs) awaitCancellation()
                    return long.episodePage(seriesId, seasonId, startIndex, limit)
                }
            },
            SavedLibrary.None, checkServer = { false },
        )
        runCurrent()
        hangs = true
        m.loadMoreEpisodes()
        runCurrent()
        m.refresh()
        runCurrent()
        assertEquals("Can't reach the server", m.data.moreEpisodesError)
        assertEquals(false, m.data.loadingMoreEpisodes)
        hangs = false
        m.onServerBack()
        runCurrent()
        assertEquals(200, m.episodes().size)
    }

    @Test
    fun theServersLoadsAreCountedApartFromTheSavedCopy() = runTest {
        val flaky = Flaky()
        val m = seriesModel(flaky, Saved())
        runCurrent()
        assertEquals(0, m.data.serverLoads)
        flaky.up = true
        m.refresh()
        runCurrent()
        assertEquals(1, m.data.serverLoads)
        m.refresh()
        runCurrent()
        assertEquals(2, m.data.serverLoads)
    }

    @Test
    fun aRefreshThatFindsTheSeasonEndedLeavesNoNextPageLoading() = runTest {
        var hangs = false
        var total = 250
        val m = seriesModel(
            object : SeriesSource by source {
                override suspend fun seasons(seriesId: String) = seasons.take(1)
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                    if (hangs) awaitCancellation()
                    return pageOf((1..total).map { episode("e$it", number = it) }, startIndex, limit)
                }
            },
            SavedLibrary.None,
        )
        runCurrent()
        hangs = true
        m.loadMoreEpisodes()
        runCurrent()
        hangs = false
        total = 80
        m.refresh()
        runCurrent()
        assertEquals(80, m.episodes().size)
        assertEquals(false, m.data.loadingMoreEpisodes)
    }

    @Test
    fun aNextPageThatFailsAfterTheSeasonEndedLeavesNothingToRetry() = runTest {
        val first = CompletableDeferred<Unit>()
        val next = CompletableDeferred<Unit>()
        val m = seriesModel(
            object : SeriesSource by source {
                override suspend fun seasons(seriesId: String) = seasons.take(1)
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult {
                    if (startIndex > 0) { next.await(); throw ApiException.Network(IOException("x")) }
                    first.await()
                    return pageOf((1..80).map { episode("e$it", number = it) }, startIndex, limit)
                }
            },
            object : SavedLibrary by savedLongSeason() {
                override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
                    if (startIndex > 0) null else pageOf((1..150).map { episode("e$it", number = it) }, startIndex, limit)
            },
        )
        runCurrent()
        m.loadMoreEpisodes()
        runCurrent()
        first.complete(Unit)
        runCurrent()
        next.complete(Unit)
        runCurrent()
        assertEquals(80, m.episodes().size)
        assertEquals(null, m.data.moreEpisodesError)
        assertEquals(false, m.data.loadingMoreEpisodes)
    }

    @Test
    fun aProxysNotFoundForAServerThatIsDownKeepsTheSavedSeries() = runTest {
        val m = seriesModel(
            object : SeriesSource by source { override suspend fun item(id: String): BaseItemDto = throw ApiException.NotFound() },
            Saved(), checkServer = { false },
        )
        runCurrent()
        assertEquals("Saved Show", m.data.series.name)
    }
}

private fun pageOf(all: List<BaseItemDto>, start: Int, limit: Int) = ItemsResult(all.drop(start).take(limit), all.size, start)

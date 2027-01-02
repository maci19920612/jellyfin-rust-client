package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.isServersWord
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.playback.WatchStateChanges
import dev.jellyfinrust.client.data.LoadedPages
import dev.jellyfinrust.client.data.SavedLibrary
import dev.jellyfinrust.client.data.SeriesSource
import dev.jellyfinrust.client.data.fetchUntilNew
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.SavedFirst
import dev.jellyfinrust.client.ui.components.status
import dev.jellyfinrust.client.ui.components.unreachable
import dev.jellyfinrust.client.ui.navigation.LoadStatus
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

private const val COULD_NOT_LOAD = "Couldn't load this"

private fun failure(e: Exception) = Loadable.Failed(e.message ?: COULD_NOT_LOAD)

class MovieDetailsModel(
    source: ItemSource,
    itemId: String,
    context: CoroutineContext = Dispatchers.Main,
    /** Runs before a refresh; waits for a playback stop report still on its way to the server. */
    beforeRefresh: suspend () -> Unit = {},
    /** Shown until [source] answers, and for as long as it fails. */
    saved: SavedLibrary = SavedLibrary.None,
    /** Asks the server whether it is there; see [refresh]. */
    checkServer: suspend () -> Boolean = { true },
) : ScreenModel(context) {
    private val movie = SavedFirst(scope, { saved.item(itemId) }, { source.item(itemId) }, beforeRefresh, checkServer, COULD_NOT_LOAD)
    val state: StateFlow<Loadable<BaseItemDto>> = movie.state
    /** Whether a [refresh] is running. */
    val refreshing: StateFlow<Boolean> = movie.refreshing

    init {
        movie.load()
    }

    fun reload() {
        movie.retry()
    }

    /** Swiped down: checks the server first, also when it is known to be offline, then loads the item again. */
    fun refresh() = movie.refresh()

    override fun retryFailed() {
        movie.load()
    }
    override val loadStatus get() = movie.status

    private var shown = false

    /**
     * The screen is showing (again). Coming back, for example from the player, reloads the item
     * after playback's reports, so "Resume" shows the new position. Loaded content stays on screen
     * meanwhile and if that fails; a [reload] replaces this refresh.
     */
    fun onShown() {
        if (shown) movie.loadAfterPlayback()
        shown = true
    }
}

data class SeriesData(
    val series: BaseItemDto,
    val seasons: List<BaseItemDto>,
    val selectedSeasonId: String?,
    val episodes: Loadable<List<BaseItemDto>>,
    /** More episodes are on the server; the list asks for them as it nears its end. */
    val moreEpisodes: Boolean = false,
    /** Why the last page failed; the list shows Retry. */
    val moreEpisodesError: String? = null,
    val loadingMoreEpisodes: Boolean = false,
    /** How often the server has given the series to this screen; 0 while only the saved copy is shown. */
    val serverLoads: Int = 1,
)

class SeriesDetailsModel(
    private val source: SeriesSource,
    private val seriesId: String,
    context: CoroutineContext = Dispatchers.Main,
    initialSeasonId: String? = null,
    /** Runs before the refresh when the screen is shown again (see [onShown]). */
    private val beforeRefresh: suspend () -> Unit = {},
    /** What playback changed; [onShown] refreshes the loaded episodes among them through [byIds]. */
    private val changes: WatchStateChanges = WatchStateChanges(),
    private val byIds: ItemsByIdSource = ItemsByIdSource { emptyList() },
    /** Shown until [source] answers, and for as long as it fails: the series, its seasons and each page of episodes. */
    private val saved: SavedLibrary = SavedLibrary.None,
    /** Asks the server whether it is there; see [refresh]. */
    private val checkServer: suspend () -> Boolean = { true },
) : ScreenModel(context) {
    /** The season to show after a (re)load: the one opened, then the one last picked. */
    private var preferredSeasonId = initialSeasonId
    private val current = MutableStateFlow<Loadable<SeriesData>>(Loadable.Opening)
    val state: StateFlow<Loadable<SeriesData>> = current.asStateFlow()
    private val pulled = MutableStateFlow(false)
    /** Whether a [refresh] is running. */
    val refreshing: StateFlow<Boolean> = pulled.asStateFlow()

    /** How the last requests stand: Failed also while the saved copy is shown, so they are made again once the server is back. */
    private val seriesLoad = MutableStateFlow(LoadStatus.Loading)
    private val episodesLoad = MutableStateFlow(LoadStatus.Loaded)

    /** Loads the series and its seasons. */
    private var loadJob: Job? = null
    /** Loads the shown season's episodes, and asks for the pages shown from the saved copy. */
    private var episodesJob: Job? = null
    /** Adds the next page. */
    private var moreJob: Job? = null

    /** False while a saved series is shown whose seasons were never saved. */
    private var seasonsKnown = false

    private var episodesSeasonId: String? = null
    private var pages = LoadedPages(LibraryRepository.EPISODE_PAGE_SIZE)

    // After what a load sets: it may be done, on another thread, before the rest of the constructor.
    init {
        load()
    }

    /** The user's Retry: checks the server first, which is not asked again for saved things while it is known to be offline. */
    fun reload() = load(check = true)

    private fun load(check: Boolean = false) {
        loadJob?.cancel()
        if (current.value !is Loadable.Ready) current.value = Loadable.Opening
        seriesLoad.value = LoadStatus.Loading
        loadJob = scope.launch {
            try {
                if (current.value !is Loadable.Ready) showSaved()
                if (check && !checkServer()) throw unreachable()
                val series = source.item(seriesId)
                showSeries(series, source.seasons(seriesId).distinctBy { it.id }) // the season chips key on ids
                seriesLoad.value = LoadStatus.Loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val shown = (current.value as? Loadable.Ready)?.value
                if (shown == null || (shown.serverLoads == 0 && e.isServersWord() && checkServer())) {
                    episodesJob?.cancel()
                    moreJob?.cancel()
                    episodesLoad.value = LoadStatus.Loaded // nothing of it is on its way
                    current.value = failure(e)
                } else if (!seasonsKnown) {
                    updateData { it.copy(episodes = failure(e)) }
                }
                seriesLoad.value = LoadStatus.Failed
            }
        }
    }

    /** The saved series with its seasons and first episodes, as far as they are saved. */
    private suspend fun showSaved() {
        val series = saved.item(seriesId)
        if (series == null) {
            current.value = Loadable.Loading
            return
        }
        val seasons = saved.seasons(seriesId)?.distinctBy { it.id }
        if (seasons == null) {
            seasonsKnown = false
            current.value = Loadable.Ready(SeriesData(series, emptyList(), null, Loadable.Loading, serverLoads = 0))
            return
        }
        val pick = pick(seasons, null)
        val page = saved.episodePage(seriesId, pick, 0, LibraryRepository.EPISODE_PAGE_SIZE)
        current.value = Loadable.Ready(SeriesData(series, seasons, pick, Loadable.Loading, serverLoads = 0))
        seasonsKnown = true
        loadEpisodes(pick, page)
    }

    private fun showSeries(series: BaseItemDto, seasons: List<BaseItemDto>) {
        val shown = (current.value as? Loadable.Ready)?.value
        val pick = pick(seasons, shown?.selectedSeasonId)
        val loads = (shown?.serverLoads ?: 0) + 1
        if (shown != null && seasonsKnown && pick == shown.selectedSeasonId) {
            updateData { it.copy(series = series, seasons = seasons, serverLoads = loads) } // its episodes are asked for on their own
            return
        }
        current.value = Loadable.Ready(SeriesData(series, seasons, pick, Loadable.Opening, serverLoads = loads))
        seasonsKnown = true
        loadEpisodes(pick) // of the whole series when it has no seasons: episodes straight in it
    }

    private fun pick(seasons: List<BaseItemDto>, shownSeasonId: String?): String? =
        (seasons.firstOrNull { it.id == preferredSeasonId } ?: seasons.firstOrNull { it.id == shownSeasonId } ?: seasons.firstOrNull())?.id

    fun selectSeason(seasonId: String) {
        val data = (current.value as? Loadable.Ready)?.value ?: return
        preferredSeasonId = seasonId
        if (seasonId == data.selectedSeasonId && data.episodes is Loadable.Ready) {
            refreshEpisodes()
            return
        }
        updateData { it.copy(selectedSeasonId = seasonId, episodes = Loadable.Opening) }
        loadEpisodes(seasonId)
    }

    /** Retries the episode list of what is shown: the selected season, or the whole series. */
    fun retryEpisodes() = retryEpisodes(check = true)

    private fun retryEpisodes(check: Boolean) {
        val data = (current.value as? Loadable.Ready)?.value ?: return
        if (seasonsKnown) {
            updateData { it.copy(episodes = Loadable.Opening) }
            loadEpisodes(data.selectedSeasonId)
        } else {
            updateData { it.copy(episodes = Loadable.Loading) }
            load(check) // which season to ask for isn't known yet
        }
    }

    /**
     * Swiped down: checks the server first, also when it is known to be offline, then loads the
     * series, its seasons and the loaded episodes again. What is shown stays until each answer.
     */
    fun refresh() {
        if (pulled.value) return
        pulled.value = true
        scope.launch {
            // They may hang on a dead connection, and are made again anyway.
            loadJob?.cancel()
            episodesJob?.cancel()
            moreJob?.cancel()
            seriesLoad.value = LoadStatus.Loading
            if (checkServer()) {
                beforeRefresh()
                load()
                if (seasonsKnown) refreshEpisodes()
                loadJob?.join()
                episodesJob?.join() // as it is now: another one when the season shown is gone
                val data = (current.value as? Loadable.Ready)?.value
                // The next page the list was waiting for: it asks only once by itself.
                if (moreJob?.isActive != true && data != null && (data.loadingMoreEpisodes || data.moreEpisodesError != null)) loadMoreEpisodes()
            } else {
                if (current.value !is Loadable.Ready) current.value = failure(unreachable())
                updateData { if (it.episodes is Loadable.Ready) it else it.copy(episodes = failure(unreachable())) }
                updateData { if (it.loadingMoreEpisodes) it.copy(loadingMoreEpisodes = false, moreEpisodesError = unreachable().message) else it }
                if (seasonsKnown) episodesLoad.value = LoadStatus.Failed
                seriesLoad.value = LoadStatus.Failed
            }
        }.invokeOnCompletion { pulled.value = false }
    }

    /** What failed: the series, the season's episodes, their next page. */
    override fun retryFailed() {
        val data = (current.value as? Loadable.Ready)?.value ?: return load()
        if (!seasonsKnown) return retryEpisodes(check = false)
        if (seriesLoad.value == LoadStatus.Failed) load()
        if (data.episodes !is Loadable.Ready) retryEpisodes(check = false)
        else if (episodesLoad.value == LoadStatus.Failed) fetchEpisodes()
        if (data.moreEpisodesError != null) loadMoreEpisodes()
    }

    override val loadStatus get() = combine(current, seriesLoad, episodesLoad) { state, series, episodes ->
        val data = (state as? Loadable.Ready)?.value ?: return@combine state.status()
        when {
            series == LoadStatus.Loading || episodes == LoadStatus.Loading || data.loadingMoreEpisodes -> LoadStatus.Loading
            series == LoadStatus.Failed || episodes == LoadStatus.Failed || data.moreEpisodesError != null -> LoadStatus.Failed
            else -> LoadStatus.Loaded
        }
    }

    /** Shows [seasonId]'s first page from the saved copy ([savedPage], when it was read already), then the server's. */
    private fun loadEpisodes(seasonId: String?, savedPage: ItemsResult? = null) {
        episodesJob?.cancel()
        moreJob?.cancel()
        episodesSeasonId = seasonId
        pages = LoadedPages(LibraryRepository.EPISODE_PAGE_SIZE)
        updateData { it.copy(moreEpisodes = false, moreEpisodesError = null, loadingMoreEpisodes = false) }
        if (savedPage != null) {
            pages.put(0, savedPage, fresh = false)
            showEpisodes()
        }
        fetchEpisodes()
    }

    private fun refreshEpisodes() {
        pages.expire()
        fetchEpisodes()
    }

    /** Asks the server for each page that is shown from the saved copy, or for the first one, and puts the answer in its place. */
    private fun fetchEpisodes() {
        episodesJob?.cancel()
        episodesLoad.value = LoadStatus.Loading
        val pages = pages
        val seasonId = episodesSeasonId
        episodesJob = scope.launch {
            try {
                if (pages.isEmpty) {
                    val page = saved.episodePage(seriesId, seasonId, 0, LibraryRepository.EPISODE_PAGE_SIZE)
                    if (page == null) {
                        updateData { it.copy(episodes = Loadable.Loading) }
                    } else {
                        pages.put(0, page, fresh = false)
                        showEpisodes()
                    }
                }
                while (true) {
                    val start = pages.firstToFetch() ?: break
                    pages.put(start, source.episodePage(seriesId, seasonId, start, LibraryRepository.EPISODE_PAGE_SIZE), fresh = true)
                    showEpisodes()
                }
                episodesLoad.value = LoadStatus.Loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (pages.isEmpty) updateData { it.copy(episodes = failure(e)) }
                episodesLoad.value = LoadStatus.Failed
            }
        }
    }

    private fun showEpisodes() {
        val list = pages.list()
        updateData {
            val shown = it.copy(episodes = Loadable.Ready(list.items), moreEpisodes = !list.endReached)
            if (list.endReached) shown.copy(moreEpisodesError = null, loadingMoreEpisodes = false) else shown // no next page to wait for
        }
    }

    /**
     * Adds the next page of episodes, if there is one and none is on its way. A saved page is added
     * at once, and the server asked for it after.
     */
    fun loadMoreEpisodes() {
        val data = (current.value as? Loadable.Ready)?.value ?: return
        val shown = (data.episodes as? Loadable.Ready)?.value ?: return
        if (!data.moreEpisodes || moreJob?.isActive == true) return
        val pages = pages
        val seasonId = episodesSeasonId
        updateData { it.copy(moreEpisodesError = null, loadingMoreEpisodes = true) }
        moreJob = scope.launch {
            try {
                val paged = fetchUntilNew(shown, pages.list().nextStart, LibraryRepository.EPISODE_PAGE_SIZE) { from ->
                    val page = saved.episodePage(seriesId, seasonId, from, LibraryRepository.EPISODE_PAGE_SIZE)
                    (page ?: source.episodePage(seriesId, seasonId, from, LibraryRepository.EPISODE_PAGE_SIZE))
                        .also { pages.put(from, it, fresh = page == null) }
                }
                if (paged.endReached && !pages.list().endReached) pages.complete()
                showEpisodes()
                updateData { it.copy(loadingMoreEpisodes = false) }
                if (pages.firstToFetch() != null && episodesJob?.isActive != true) fetchEpisodes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "Couldn't load more episodes"
                // Nothing to retry when a refresh has found meanwhile that the season ends here.
                updateData { it.copy(moreEpisodesError = message.takeIf { _ -> it.moreEpisodes }, loadingMoreEpisodes = false) }
            }
        }
    }

    /** Changes up to here are on screen. */
    private var seen = changes.mark()
    private var refreshingWatched: Job? = null

    /**
     * Called each time the screen is shown. The loaded episodes whose watch state playback changed
     * since (see [WatchStateChanges]) are fetched again in one request, with the series itself,
     * after [beforeRefresh]; only their watch state is taken over, in place by id, so the pages,
     * the scroll position and the details the list request brought stay. Nothing played here, no
     * request. A failed refresh leaves the list as it was, and the next visit tries again.
     */
    fun onShown() {
        val upTo = changes.mark()
        val loaded = ((current.value as? Loadable.Ready)?.value?.episodes as? Loadable.Ready)?.value
            ?.mapTo(HashSet()) { it.id }.orEmpty()
        val changed = changes.changedSince(seen)
        val episodeIds = changed.filter { it in loaded }
        if (episodeIds.isEmpty()) {
            seen = upTo // nothing on screen was watched; pages loaded from now on have the new state
            return
        }
        val ids = episodeIds + seriesId
        refreshingWatched?.cancel()
        refreshingWatched = scope.launch {
            try {
                beforeRefresh()
                // Answers asked for before playback would put the old watch state back over the new one.
                loadJob?.join()
                if (pages.firstToFetch() != null) episodesJob?.join()
                val fresh = ids.chunked(LibraryRepository.PAGE_SIZE).flatMap { byIds.itemsByIds(it) }.associateBy { it.id }
                fun BaseItemDto.withFreshWatchState() = fresh[id]?.let { copy(userData = it.userData) } ?: this
                pages.update { it.withFreshWatchState() }
                updateData { it.copy(series = it.series.withFreshWatchState()) }
                if (!pages.isEmpty) showEpisodes()
                seen = upTo
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep what's shown; the next visit tries again.
            }
        }
    }

    private fun updateData(change: (SeriesData) -> SeriesData) {
        current.update { state -> if (state is Loadable.Ready) Loadable.Ready(change(state.value)) else state }
    }
}

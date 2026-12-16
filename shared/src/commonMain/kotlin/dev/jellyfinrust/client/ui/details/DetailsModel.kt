package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.playback.WatchStateChanges
import dev.jellyfinrust.client.data.SeriesSource
import dev.jellyfinrust.client.data.appendPage
import dev.jellyfinrust.client.data.fetchUntilNew
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.status
import dev.jellyfinrust.client.ui.navigation.LoadStatus
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

private fun failure(e: Exception) = Loadable.Failed(e.message ?: "Couldn't load this")

class MovieDetailsModel(
    private val source: ItemSource,
    private val itemId: String,
    context: CoroutineContext = Dispatchers.Main,
    /** Runs before a refresh; waits for a playback stop report still on its way to the server. */
    private val beforeRefresh: suspend () -> Unit = {},
) : ScreenModel(context) {
    private val current = MutableStateFlow<Loadable<BaseItemDto>>(Loadable.Loading)
    val state: StateFlow<Loadable<BaseItemDto>> = current.asStateFlow()
    private var loadJob: Job? = null

    init {
        reload()
    }

    fun reload() {
        loadJob?.cancel()
        current.value = Loadable.Loading
        loadJob = scope.launch {
            current.value = try {
                Loadable.Ready(source.item(itemId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
            }
        }
    }

    override fun retryFailed() = reload()
    override val loadStatus get() = current.map { it.status() }

    private var shown = false

    /**
     * The screen is showing (again). Coming back, for example from the player, reloads the item
     * after [beforeRefresh], so "Resume" shows the new position. Loaded content stays on screen
     * meanwhile and if that fails; a [reload] replaces this refresh.
     */
    fun onShown() {
        if (!shown) {
            shown = true
            return
        }
        val quiet = current.value is Loadable.Ready
        loadJob?.cancel()
        if (!quiet) current.value = Loadable.Loading
        loadJob = scope.launch {
            try {
                beforeRefresh()
                current.value = Loadable.Ready(source.item(itemId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!quiet) current.value = failure(e)
            }
        }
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
) : ScreenModel(context) {
    /** The season to show after a (re)load: the one opened, then the one last picked. */
    private var preferredSeasonId = initialSeasonId
    private val current = MutableStateFlow<Loadable<SeriesData>>(Loadable.Loading)
    val state: StateFlow<Loadable<SeriesData>> = current.asStateFlow()
    private var episodesJob: Job? = null
    private var loadJob: Job? = null

    init {
        reload()
    }

    fun reload() {
        loadJob?.cancel()
        episodesJob?.cancel()
        current.value = Loadable.Loading
        loadJob = scope.launch {
            try {
                val series = source.item(seriesId)
                val seasons = source.seasons(seriesId).distinctBy { it.id } // the season chips key on ids
                val pick = seasons.firstOrNull { it.id == preferredSeasonId }?.id ?: seasons.firstOrNull()?.id
                current.value = Loadable.Ready(SeriesData(series, seasons, pick, Loadable.Loading))
                if (pick != null) selectSeason(pick) else loadEpisodes(seasonId = null) // episodes straight in the series
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.value = failure(e)
            }
        }
    }

    fun selectSeason(seasonId: String) {
        val ready = current.value as? Loadable.Ready ?: return
        preferredSeasonId = seasonId
        current.value = Loadable.Ready(ready.value.copy(selectedSeasonId = seasonId, episodes = Loadable.Loading))
        loadEpisodes(seasonId)
    }

    /** Retries the episode list of what is shown: the selected season, or the whole series. */
    fun retryEpisodes() {
        val ready = current.value as? Loadable.Ready ?: return
        ready.value.selectedSeasonId?.let(::selectSeason) ?: run {
            current.value = Loadable.Ready(ready.value.copy(episodes = Loadable.Loading))
            loadEpisodes(seasonId = null)
        }
    }

    /** The whole screen, the season's episodes, or their next page. */
    override fun retryFailed() {
        val data = (current.value as? Loadable.Ready)?.value
        when {
            data == null -> reload()
            data.episodes is Loadable.Failed -> retryEpisodes()
            else -> loadMoreEpisodes()
        }
    }

    override val loadStatus get() = current.map { state ->
        val data = (state as? Loadable.Ready)?.value
        when {
            data == null -> state.status()
            data.episodes !is Loadable.Ready -> data.episodes.status()
            data.loadingMoreEpisodes -> LoadStatus.Loading
            data.moreEpisodesError != null -> LoadStatus.Failed
            else -> LoadStatus.Loaded
        }
    }

    private var episodesSeasonId: String? = null
    private var nextEpisodeStart = 0

    private fun loadEpisodes(seasonId: String?) {
        episodesJob?.cancel()
        episodesSeasonId = seasonId
        nextEpisodeStart = 0
        episodesJob = scope.launch {
            try {
                val page = source.episodePage(seriesId, seasonId, 0, LibraryRepository.EPISODE_PAGE_SIZE)
                val paged = appendPage(emptyList(), page, 0, LibraryRepository.EPISODE_PAGE_SIZE)
                nextEpisodeStart = paged.nextStart
                updateData { it.copy(episodes = Loadable.Ready(paged.items), moreEpisodes = !paged.endReached, moreEpisodesError = null, loadingMoreEpisodes = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateData { it.copy(episodes = failure(e), moreEpisodes = false, loadingMoreEpisodes = false) }
            }
        }
    }

    /** Fetches the next page of episodes, if there is one and none is on its way. */
    fun loadMoreEpisodes() {
        val data = (current.value as? Loadable.Ready)?.value ?: return
        val shown = (data.episodes as? Loadable.Ready)?.value ?: return
        if (!data.moreEpisodes || episodesJob?.isActive == true) return
        val start = nextEpisodeStart
        val seasonId = episodesSeasonId
        updateData { it.copy(moreEpisodesError = null, loadingMoreEpisodes = true) }
        episodesJob = scope.launch {
            try {
                val paged = fetchUntilNew(shown, start, LibraryRepository.EPISODE_PAGE_SIZE) { from ->
                    source.episodePage(seriesId, seasonId, from, LibraryRepository.EPISODE_PAGE_SIZE)
                }
                nextEpisodeStart = paged.nextStart
                // Append only the new ones to the list as it is now: a refresh may have swapped in newer copies meanwhile.
                val added = paged.items.drop(shown.size)
                updateData { d ->
                    val now = (d.episodes as? Loadable.Ready)?.value ?: shown
                    val have = now.mapTo(HashSet()) { it.id }
                    d.copy(episodes = Loadable.Ready(now + added.filter { it.id !in have }), moreEpisodes = !paged.endReached, loadingMoreEpisodes = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateData { it.copy(moreEpisodesError = e.message ?: "Couldn't load more episodes", loadingMoreEpisodes = false) }
            }
        }
    }

    /** Changes up to here are on screen. */
    private var seen = changes.mark()
    private var refreshing: Job? = null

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
            seen = upTo // pages loaded from now on come fresh anyway
            return
        }
        val ids = episodeIds + seriesId
        refreshing?.cancel()
        refreshing = scope.launch {
            try {
                beforeRefresh()
                val fresh = ids.chunked(LibraryRepository.PAGE_SIZE).flatMap { byIds.itemsByIds(it) }.associateBy { it.id }
                fun BaseItemDto.withFreshWatchState() = fresh[id]?.let { copy(userData = it.userData) } ?: this
                updateData { d ->
                    d.copy(
                        series = d.series.withFreshWatchState(),
                        episodes = (d.episodes as? Loadable.Ready)?.let { Loadable.Ready(it.value.map { e -> e.withFreshWatchState() }) } ?: d.episodes,
                    )
                }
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

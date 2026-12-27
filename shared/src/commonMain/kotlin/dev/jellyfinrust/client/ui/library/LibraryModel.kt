package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.lazy.grid.LazyGridState
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.PageSource
import dev.jellyfinrust.client.data.Paged
import dev.jellyfinrust.client.data.appendPage
import dev.jellyfinrust.client.data.fetchUntilNew
import dev.jellyfinrust.client.playback.WatchStateChanges
import dev.jellyfinrust.client.ui.components.unreachable
import dev.jellyfinrust.client.ui.navigation.LoadStatus
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

data class LibraryState(
    val items: List<BaseItemDto> = emptyList(),
    /** True once the server has nothing more to give. */
    val endReached: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    /** Offline, what can be played, listed first (see [availableOffline]); some may not be in [items] yet. Empty online. */
    val available: List<BaseItemDto> = emptyList(),
)

/** A library's items, fetched a page at a time as the grid nears its end. */
class LibraryModel(
    private val source: PageSource,
    private val libraryId: String,
    private val collectionType: String?,
    context: CoroutineContext = Dispatchers.Main,
    /** Runs before the refresh when the screen is shown again (see [onShown]). */
    private val beforeRefresh: suspend () -> Unit = {},
    /** What playback changed; [onShown] refreshes those items through [byIds]. */
    private val changes: WatchStateChanges = WatchStateChanges(),
    private val byIds: ItemsByIdSource = ItemsByIdSource { emptyList() },
    /** [source] without a saved copy standing in for a server that fails, for [refresh]. */
    private val fromServer: PageSource = source,
    /** Asks the server whether it is there, whatever is known about it. Must not hang. */
    private val checkServer: suspend () -> Boolean = { true },
    /** What can be played now, while offline (see [availableOffline]). */
    available: Flow<List<BaseItemDto>> = emptyFlow(),
) : ScreenModel(context) {
    private val current = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = current.asStateFlow()

    private val pulled = MutableStateFlow(false)
    /** Whether a [refresh] is running. */
    val refreshing: StateFlow<Boolean> = pulled.asStateFlow()

    /** Kept here so going back to the library restores the scroll position. */
    val gridState = LazyGridState()

    /** The server offset of the next page; it differs from items.size once repeats are dropped. */
    private var nextStart = 0
    private var pageJob: Job? = null
    /** The last item in view, as the grid reported it. */
    private var lastVisible = 0

    // After what a load sets, or the initial values would replace it.
    init {
        loadNext()
        scope.launch { available.collect { list -> current.update { it.copy(available = list) } } }
    }

    fun loadMoreIfNeeded(lastVisibleIndex: Int) {
        lastVisible = lastVisibleIndex
        val s = current.value
        if (s.error != null) return // wait for an explicit retry
        if (lastVisibleIndex >= s.items.size - PREFETCH_DISTANCE) loadNext()
    }

    /** Changes up to here are on screen. */
    private var seen = changes.mark()
    private var watched: Job? = null

    /**
     * Called each time the screen is shown. Items in the grid whose watch state playback changed
     * since (see [WatchStateChanges]) are fetched again in one request, after [beforeRefresh], and
     * swapped in by id: the items, their order, the paging and the scroll position stay. Nothing
     * played, no request. A failed refresh leaves the grid as it was, and the next visit tries again.
     */
    fun onShown() {
        val upTo = changes.mark()
        val inGrid = current.value.items.mapTo(HashSet()) { it.id }
        val ids = changes.changedSince(seen).filter { it in inGrid }
        if (ids.isEmpty()) {
            seen = upTo // pages loaded from now on come fresh anyway
            return
        }
        watched?.cancel()
        watched = scope.launch {
            try {
                beforeRefresh()
                val fresh = ids.chunked(LibraryRepository.PAGE_SIZE).flatMap { byIds.itemsByIds(it) }.associateBy { it.id }
                current.update { s -> s.copy(items = s.items.map { fresh[it.id] ?: it }) }
                seen = upTo
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep what's shown; the next visit tries again.
            }
        }
    }

    /**
     * Swiped down: checks the server first, also when it is known to be offline, then puts its first
     * page in place of the grid's items; the rest is paged in again from there. What is shown stays
     * until then, and if the refresh fails. Paging goes on meanwhile: a page still on its way is
     * dropped when the list is replaced, and arrives as ever when the refresh fails.
     */
    fun refresh() {
        if (pulled.value) return
        pulled.value = true
        scope.launch {
            try {
                if (!checkServer()) throw unreachable()
                val upTo = changes.mark()
                beforeRefresh()
                val page = fromServer.page(libraryId, collectionType, 0, LibraryRepository.PAGE_SIZE)
                replaceWith(appendPage(emptyList(), page, 0, LibraryRepository.PAGE_SIZE), upTo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An error only where nothing is on screen, and no first page on its way to it.
                current.update { if (it.items.isEmpty() && !it.endReached && !it.loadingMore) it.copy(error = e.message ?: COULD_NOT_LOAD) else it }
            }
        }.invokeOnCompletion { pulled.value = false }
    }

    /** Starts the grid over with [first], which has every watch state changed [upTo] there. */
    private fun replaceWith(first: Paged, upTo: Long) {
        pageJob?.cancel()
        watched?.cancel()
        nextStart = first.nextStart
        // What is available offline is not from the pages: it goes on its own when the app is online.
        current.update { LibraryState(first.items, endReached = first.endReached, available = it.available) }
        seen = upTo
        onShown() // what was played while the page was on its way
        loadMoreIfNeeded(lastVisible.coerceAtMost(first.items.lastIndex)) // the grid doesn't report an end already in view again
    }

    fun retry() {
        current.update { it.copy(error = null) }
        loadNext()
    }

    override fun retryFailed() = retry()
    override val loadStatus get() = combine(current, pulled) { it, refreshing ->
        when {
            it.loadingMore || refreshing -> LoadStatus.Loading
            it.error != null -> LoadStatus.Failed
            else -> LoadStatus.Loaded
        }
    }

    private fun loadNext() {
        val s = current.value
        if (s.loadingMore || s.endReached) return
        current.update { it.copy(loadingMore = true) }
        val start = nextStart
        pageJob = scope.launch {
            try {
                val before = current.value.items
                val paged = fetchUntilNew(before, start, LibraryRepository.PAGE_SIZE) { from ->
                    source.page(libraryId, collectionType, from, LibraryRepository.PAGE_SIZE)
                }
                ensureActive() // dropped meanwhile: it belongs to the list that was replaced
                nextStart = paged.nextStart
                // Append only the new items to the list as it is now: a refresh may have swapped in
                // newer copies of the loaded ones meanwhile.
                val added = paged.items.drop(before.size)
                current.update { s ->
                    val shown = s.items.mapTo(HashSet()) { it.id }
                    s.copy(items = s.items + added.filter { it.id !in shown }, endReached = paged.endReached, loadingMore = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive() // a dropped page has nothing to say about the list that replaced it
                current.update { it.copy(loadingMore = false, error = e.message ?: COULD_NOT_LOAD) }
            }
        }
    }

    private companion object {
        const val PREFETCH_DISTANCE = 15
        const val COULD_NOT_LOAD = "Couldn't load the library"
    }
}

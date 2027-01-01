package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.lazy.grid.LazyGridState
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.isServersWord
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.LoadedPages
import dev.jellyfinrust.client.data.PageSource
import dev.jellyfinrust.client.data.SavedPageSource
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
    /** Pages as last seen from the server, shown at once before [source] answers. Never asks the server. */
    private val saved: SavedPageSource = SavedPageSource { _, _, _, _ -> null },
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

    /** How the background load/refresh of [pages] stands: Failed also while saved pages are shown. */
    private val pagesLoad = MutableStateFlow(LoadStatus.Loading)
    private var pages = LoadedPages(LibraryRepository.PAGE_SIZE)
    private var pageJob: Job? = null
    private var fetchJob: Job? = null
    /** The last item in view, as the grid reported it. */
    private var lastVisible = 0

    // After what a load sets, or the initial values would replace it.
    init {
        fetchPages()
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
                if (pages.firstToFetch() != null) fetchJob?.join()
                val fresh = ids.chunked(LibraryRepository.PAGE_SIZE).flatMap { byIds.itemsByIds(it) }.associateBy { it.id }
                pages.update { fresh[it.id] ?: it }
                if (!pages.isEmpty) showPages()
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
     * until then, and if the refresh fails (but see [hidesServersWord]). What is on its way meanwhile is
     * dropped when the list is replaced, and arrives as ever when the refresh fails, with one exception:
     * when the server doesn't answer the check, the first page and the pages shown from the saved copy
     * are not waited for any longer, and are asked for again once the server is back.
     */
    fun refresh() {
        if (pulled.value) return
        pulled.value = true
        scope.launch {
            var reachable = false
            try {
                reachable = checkServer()
                if (!reachable) throw unreachable()
                val upTo = changes.mark()
                beforeRefresh()
                val page = fromServer.page(libraryId, collectionType, 0, LibraryRepository.PAGE_SIZE)
                replaceWith(page, upTo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (hidesServersWord(e)) {
                    fetchJob?.cancel()
                    showError(e)
                    return@launch
                }
                if (!reachable && fetchJob?.isActive == true) { // it may hang on a dead connection
                    fetchJob?.cancel()
                    pagesLoad.value = LoadStatus.Failed
                }
                // An error only where nothing is on screen, and the first page is not on its way.
                if (pages.isEmpty && fetchJob?.isActive != true) showError(e)
            }
        }.invokeOnCompletion { pulled.value = false }
    }

    /** Whether only saved pages are shown although the server says the library is gone or moved ([isServersWord]). */
    private suspend fun hidesServersWord(e: Exception) =
        pages.onlySaved && e.isServersWord() && checkServer() && pages.onlySaved // a page may have arrived during the check

    /** Shows [e] in place of the pages. */
    private fun showError(e: Exception) {
        pageJob?.cancel()
        watched?.cancel()
        pages = LoadedPages(LibraryRepository.PAGE_SIZE)
        current.update { LibraryState(error = e.message ?: COULD_NOT_LOAD, available = it.available) }
        pagesLoad.value = LoadStatus.Failed
    }

    /** Starts the grid over with [first], which has every watch state changed [upTo] there. */
    private fun replaceWith(first: ItemsResult, upTo: Long) {
        fetchJob?.cancel()
        pageJob?.cancel()
        watched?.cancel()
        pages = pages.startOver(first)
        val list = pages.list()
        pagesLoad.value = LoadStatus.Loaded
        // What is available offline is not from the pages: it goes on its own when the app is online.
        current.update { LibraryState(list.items, endReached = list.endReached, available = it.available) }
        seen = upTo
        onShown() // what was played while the page was on its way
        loadMoreIfNeeded(lastVisible.coerceAtMost(list.items.lastIndex)) // the grid doesn't report an end already in view again
    }

    fun retry() {
        current.update { it.copy(error = null) }
        if (pages.isEmpty) fetchPages() else loadNext()
    }

    override fun retryFailed() {
        if (pages.isEmpty || current.value.error != null) retry()
        else if (pages.firstToFetch() != null && fetchJob?.isActive != true) fetchPages()
    }

    override val loadStatus get() = combine(current, pulled, pagesLoad) { it, refreshing, pages ->
        when {
            it.loadingMore || refreshing || pages == LoadStatus.Loading -> LoadStatus.Loading
            it.error != null || pages == LoadStatus.Failed -> LoadStatus.Failed
            else -> LoadStatus.Loaded
        }
    }

    /** Shows page 0 from the saved copy when empty, then asks the server for each page still shown from the saved copy. */
    private fun fetchPages() {
        fetchJob?.cancel()
        pagesLoad.value = LoadStatus.Loading
        val target = pages
        fetchJob = scope.launch {
            try {
                if (target.isEmpty) {
                    val savedFirst = saved.savedPage(libraryId, collectionType, 0, LibraryRepository.PAGE_SIZE)
                    ensureActive()
                    if (savedFirst == null) {
                        current.update { it.copy(loadingMore = true, error = null) }
                    } else {
                        target.put(0, savedFirst, fresh = false)
                        showPages(loadingMore = false)
                    }
                }
                while (true) {
                    val start = target.firstToFetch() ?: break
                    val fresh = source.page(libraryId, collectionType, start, LibraryRepository.PAGE_SIZE)
                    ensureActive()
                    target.put(start, fresh, fresh = true)
                    showPages(loadingMore = pageJob?.isActive == true)
                }
                pagesLoad.value = LoadStatus.Loaded
                val list = target.list()
                if (!list.endReached && lastVisible > 0) loadMoreIfNeeded(lastVisible.coerceAtMost(list.items.lastIndex))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val hidden = hidesServersWord(e)
                ensureActive() // the list may have been replaced during the check
                if (target.isEmpty || hidden) showError(e) else pagesLoad.value = LoadStatus.Failed
            }
        }
    }

    private fun showPages(loadingMore: Boolean? = null) {
        val list = pages.list()
        current.update { s ->
            val next = s.copy(items = list.items, endReached = list.endReached)
            when {
                list.endReached -> next.copy(loadingMore = false, error = null)
                loadingMore != null -> next.copy(loadingMore = loadingMore)
                else -> next
            }
        }
    }

    private fun loadNext() {
        val s = current.value
        if (s.loadingMore || s.endReached) return
        if (pages.isEmpty) {
            fetchPages()
            return
        }
        current.update { it.copy(loadingMore = true, error = null) }
        val target = pages
        val start = target.list().nextStart
        pageJob = scope.launch {
            try {
                val before = target.list().items
                val paged = fetchUntilNew(before, start, LibraryRepository.PAGE_SIZE) { from ->
                    val savedPage = saved.savedPage(libraryId, collectionType, from, LibraryRepository.PAGE_SIZE)
                    val page = savedPage ?: source.page(libraryId, collectionType, from, LibraryRepository.PAGE_SIZE)
                    ensureActive() // dropped meanwhile: it belongs to the list that was replaced
                    target.put(from, page, fresh = savedPage == null)
                    page
                }
                ensureActive()
                if (paged.endReached && !target.list().endReached) target.complete()
                showPages(loadingMore = false)
                if (target.firstToFetch() != null && fetchJob?.isActive != true) fetchPages()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive() // a dropped page has nothing to say about the list that replaced it
                // Nothing to retry when a refresh has found meanwhile that the library ends here.
                current.update { it.copy(loadingMore = false, error = (e.message ?: COULD_NOT_LOAD).takeIf { _ -> !target.list().endReached }) }
            }
        }
    }

    private companion object {
        const val PREFETCH_DISTANCE = 15
        const val COULD_NOT_LOAD = "Couldn't load the library"
    }
}

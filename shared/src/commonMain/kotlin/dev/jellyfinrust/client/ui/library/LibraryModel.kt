package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.lazy.grid.LazyGridState
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.ItemsByIdSource
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.PageSource
import dev.jellyfinrust.client.data.fetchUntilNew
import dev.jellyfinrust.client.playback.WatchStateChanges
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

data class LibraryState(
    val items: List<BaseItemDto> = emptyList(),
    /** True once the server has nothing more to give. */
    val endReached: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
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
) : ScreenModel(context) {
    private val current = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = current.asStateFlow()

    /** Kept here so going back to the library restores the scroll position. */
    val gridState = LazyGridState()

    init {
        loadNext()
    }

    fun loadMoreIfNeeded(lastVisibleIndex: Int) {
        val s = current.value
        if (s.error != null) return // wait for an explicit retry
        if (lastVisibleIndex >= s.items.size - PREFETCH_DISTANCE) loadNext()
    }

    /** Changes up to here are on screen. */
    private var seen = changes.mark()
    private var refreshing: Job? = null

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
        refreshing?.cancel()
        refreshing = scope.launch {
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

    fun retry() {
        current.update { it.copy(error = null) }
        loadNext()
    }

    override fun retryFailed() = retry()
    override val loadStatus get() = current.map {
        when {
            it.loadingMore -> LoadStatus.Loading
            it.error != null -> LoadStatus.Failed
            else -> LoadStatus.Loaded
        }
    }

    /** The server offset of the next page; it differs from items.size once repeats are dropped. */
    private var nextStart = 0

    private fun loadNext() {
        val s = current.value
        if (s.loadingMore || s.endReached) return
        current.update { it.copy(loadingMore = true) }
        val start = nextStart
        scope.launch {
            try {
                val before = current.value.items
                val paged = fetchUntilNew(before, start, LibraryRepository.PAGE_SIZE) { from ->
                    source.page(libraryId, collectionType, from, LibraryRepository.PAGE_SIZE)
                }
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
                current.update { it.copy(loadingMore = false, error = e.message ?: "Couldn't load the library") }
            }
        }
    }

    private companion object {
        const val PREFETCH_DISTANCE = 15
    }
}

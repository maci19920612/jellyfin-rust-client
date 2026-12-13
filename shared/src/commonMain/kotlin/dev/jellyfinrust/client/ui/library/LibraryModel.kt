package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.lazy.grid.LazyGridState
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.PageSource
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    fun retry() {
        current.update { it.copy(error = null) }
        loadNext()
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
                val page = source.page(libraryId, collectionType, start, LibraryRepository.PAGE_SIZE)
                nextStart = start + page.items.size
                val total = page.totalRecordCount
                val end = page.items.isEmpty() ||
                    (total != null && nextStart >= total) ||
                    (total == null && page.items.size < LibraryRepository.PAGE_SIZE)
                current.update { state ->
                    // Offset paging can repeat an item when the library changes mid-scroll; the grid keys on ids.
                    val seen = state.items.mapTo(HashSet()) { it.id }
                    val fresh = page.items.filter { seen.add(it.id) }
                    state.copy(items = state.items + fresh, endReached = end, loadingMore = false)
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

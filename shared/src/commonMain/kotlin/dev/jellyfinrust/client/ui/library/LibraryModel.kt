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
    val total: Int? = null,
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

    private fun loadNext() {
        val s = current.value
        if (s.loadingMore || (s.total != null && s.items.size >= s.total)) return
        current.update { it.copy(loadingMore = true) }
        scope.launch {
            try {
                val page = source.page(libraryId, collectionType, s.items.size, LibraryRepository.PAGE_SIZE)
                current.update {
                    it.copy(items = it.items + page.items, total = page.totalRecordCount, loadingMore = false)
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

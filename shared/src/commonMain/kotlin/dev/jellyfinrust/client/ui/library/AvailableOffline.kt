package dev.jellyfinrust.client.ui.library

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.SavedPageSource
import dev.jellyfinrust.client.data.appendPage
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.data.db.OfflineContainerEntity
import dev.jellyfinrust.client.download.DownloadsSource
import dev.jellyfinrust.client.download.StoredItem
import dev.jellyfinrust.client.ui.downloads.groupDownloads
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

/**
 * What a library can play while the server can't be reached: its downloaded movies, or its series with
 * a downloaded episode, in the library's order. Empty unless the app is offline.
 *
 * A download doesn't say which library it is from, so the library's saved pages are read for it, one at a
 * time and only until all are found: the grid's own paging stays as it is. A download can be on no saved page
 * (added to the server after they were saved, or lost between two pages saved at different times). It comes
 * last, from what was saved with it, unless a saved page of another library of this kind in [libraries] has it:
 * on none of them, it is listed in each, as there is no telling where it belongs and it must not go missing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun availableOffline(
    libraryId: String,
    collectionType: String?,
    connection: Flow<ConnectionState>,
    downloads: DownloadsSource,
    libraries: Flow<List<BaseItemDto>>,
    saved: SavedPageSource,
    work: CoroutineDispatcher = Dispatchers.Default,
): Flow<List<BaseItemDto>> {
    val shows = collectionType == "tvshows"
    // Finished rows only, so a download's progress reads nothing again.
    val finished = downloads.downloads()
        .map { rows -> rows.filter { it.state == DownloadState.Done && if (shows) it.seriesId != null else it.kind == "Movie" } }
        .distinctUntilChanged()
    // The other libraries of this kind, or null while the libraries aren't known.
    val others = libraries.map { all ->
        if (all.none { it.id == libraryId }) null else all.filter { it.collectionType == collectionType && it.id != libraryId }.map { it.id }
    }.distinctUntilChanged()
    suspend fun find(library: String, wanted: Set<String>) =
        findSaved(wanted) { start -> saved.savedPage(library, collectionType, start, LibraryRepository.PAGE_SIZE) }
    return connection.map { it == ConnectionState.Offline }.distinctUntilChanged().flatMapLatest { offline ->
        if (!offline) return@flatMapLatest flowOf(emptyList())
        combine(finished, downloads.containers().distinctUntilChanged(), others, ::Triple).mapLatest { (rows, containers, others) ->
            val wanted = rows.mapTo(HashSet()) { if (shows) it.seriesId!! else it.itemId }
            val found = find(libraryId, wanted)
            if (others == null) return@mapLatest found
            var missing = wanted - found.mapTo(HashSet()) { it.id }
            for (other in others) {
                if (missing.isEmpty()) break
                missing = missing - find(other, missing).mapTo(HashSet()) { it.id }
            }
            if (missing.isEmpty()) found else found + storedItems(rows, containers, shows).filter { it.id in missing }
        }
    }.distinctUntilChanged().flowOn(work)
}

/** The items of [wanted] on the saved pages, in their order. Stops when all are found, or at the first page that isn't saved. */
private suspend fun findSaved(wanted: Set<String>, page: suspend (start: Int) -> ItemsResult?): List<BaseItemDto> {
    val found = LinkedHashMap<String, BaseItemDto>()
    var start = 0
    while (found.size < wanted.size) {
        val paged = appendPage(emptyList(), page(start) ?: break, start, LibraryRepository.PAGE_SIZE)
        for (item in paged.items) if (item.id in wanted && item.id !in found) found[item.id] = item
        if (paged.endReached) break
        start = paged.nextStart
    }
    return found.values.toList()
}

/** The downloaded movies or series as saved with their downloads, by title. */
private fun storedItems(rows: List<DownloadEntity>, containers: List<OfflineContainerEntity>, shows: Boolean): List<BaseItemDto> {
    val groups = groupDownloads(rows, containers)
    return if (shows) {
        groups.series.map { (row) ->
            decoded { ApiJson.decodeFromString(BaseItemDto.serializer(), row.metadataJson) } ?: BaseItemDto(id = row.itemId, name = row.title, type = "Series")
        }
    } else {
        groups.movies.map { row ->
            decoded { ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson).item } ?: BaseItemDto(id = row.itemId, name = row.title, type = "Movie")
        }
    }
}

private fun decoded(decode: () -> BaseItemDto): BaseItemDto? = try {
    decode()
} catch (_: Exception) {
    null // unreadable: the row's own title has to do
}

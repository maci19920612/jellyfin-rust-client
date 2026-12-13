package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.KeyValueDao
import dev.jellyfinrust.client.data.db.KeyValueEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Saves the whole library structure for offline browsing: every page of every library, and every
 * season and episode page of every series. It asks for them exactly as the library and series
 * screens do, through the caching repository, so those screens find them offline. One request at
 * a time, in the background, so a low-end device stays responsive.
 */
class LibrarySync(
    private val libraries: suspend () -> List<BaseItemDto>,
    private val pages: PageSource,
    private val series: SeriesSource,
) {
    suspend fun saveAll() {
        for (library in libraries()) {
            val items = allPages(LibraryRepository.PAGE_SIZE) { start ->
                pages.page(library.id, library.collectionType, start, LibraryRepository.PAGE_SIZE)
            }
            if (library.collectionType != "tvshows") continue
            for (show in items) {
                val seasons = series.seasons(show.id).distinctBy { it.id }
                // As the series screen: each season's episodes, or the series' own when it has no seasons.
                val seasonIds: List<String?> = seasons.map { it.id }.ifEmpty { listOf(null) }
                for (seasonId in seasonIds) {
                    allPages(LibraryRepository.EPISODE_PAGE_SIZE) { start ->
                        series.episodePage(show.id, seasonId, start, LibraryRepository.EPISODE_PAGE_SIZE)
                    }
                }
            }
        }
    }

    private suspend fun allPages(limit: Int, fetch: suspend (Int) -> dev.jellyfinrust.client.api.ItemsResult): List<BaseItemDto> {
        var paged = Paged(emptyList(), 0, endReached = false)
        while (!paged.endReached) paged = fetchUntilNew(paged.items, paged.nextStart, limit, fetch)
        return paged.items
    }

    /**
     * Saves the library each time the server is reachable for a signed-in [owner] (server and user),
     * at most once per [INTERVAL_MS] each. A run cut short (the server went away) is tried again the
     * next time it comes back.
     */
    fun start(
        scope: CoroutineScope,
        owner: StateFlow<Pair<String, String>?>,
        connection: StateFlow<ConnectionState>,
        lastRuns: KeyValueDao,
        clock: () -> Long,
    ) {
        scope.launch {
            combine(owner, connection) { who, state -> who.takeIf { state == ConnectionState.Online } }
                .distinctUntilChanged()
                .collectLatest { who ->
                    if (who == null) return@collectLatest
                    val key = "librarySync:${who.first}:${who.second}"
                    val last = lastRuns.get(key)?.toLongOrNull()
                    if (last != null && clock() - last < INTERVAL_MS) return@collectLatest
                    try {
                        saveAll()
                        lastRuns.put(KeyValueEntity(key, clock().toString()))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Offline or a broken answer: the next time the server is back, it runs again.
                    }
                }
        }
    }

    companion object {
        const val INTERVAL_MS = 6 * 60 * 60 * 1000L
    }
}

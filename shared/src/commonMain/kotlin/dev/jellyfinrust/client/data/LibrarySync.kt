package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.KeyValueDao
import dev.jellyfinrust.client.data.db.KeyValueEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
    /** A rest before each page, so a weak processor keeps up with the screen it is also drawing. */
    private val pauseMs: Long = PAUSE_MS,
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
        while (!paged.endReached) paged = fetchUntilNew(paged.items, paged.nextStart, limit) { start -> delay(pauseMs); fetch(start) }
        return paged.items
    }

    /**
     * Saves the library each time the server is reachable for a signed-in [owner] (server and user),
     * at most once per [INTERVAL_MS] each, or per [BATTERY_SAVER_INTERVAL_MS] while [batterySaver] is on. A run cut short (the server went away) is tried again the
     * next time it comes back.
     */
    fun start(
        scope: CoroutineScope,
        owner: StateFlow<Pair<String, String>?>,
        connection: StateFlow<ConnectionState>,
        lastRuns: KeyValueDao,
        clock: () -> Long,
        /** How long the first run after start or sign-in waits once the server is reachable: the start-up and the first screen come first. */
        startDelayMs: Long = START_DELAY_MS,
        /** Puts off the next run, but not for good (the user may leave it on), and not the first: without it nothing is there offline. */
        batterySaver: StateFlow<Boolean> = MutableStateFlow(false),
    ) {
        scope.launch {
            var waitedFor: Pair<String, String>? = null // the owner whose first run has had its wait
            combine(owner, connection, batterySaver) { who, state, saving -> Triple(who, state == ConnectionState.Online, saving) }
                .distinctUntilChanged()
                .collectLatest { (who, online, saving) ->
                    if (who == null) {
                        waitedFor = null // signing back in is a new start; going offline is not
                        return@collectLatest
                    }
                    if (!online) return@collectLatest
                    val key = "librarySync:${who.first}:${who.second}"
                    val last = lastRuns.get(key)?.toLongOrNull()
                    if (last != null && clock() - last < if (saving) BATTERY_SAVER_INTERVAL_MS else INTERVAL_MS) return@collectLatest
                    try {
                        if (waitedFor != who) {
                            delay(startDelayMs)
                            waitedFor = who
                        }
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
        const val BATTERY_SAVER_INTERVAL_MS = 3 * 24 * 60 * 60 * 1000L
        const val START_DELAY_MS = 20_000L
        const val PAUSE_MS = 50L
    }
}

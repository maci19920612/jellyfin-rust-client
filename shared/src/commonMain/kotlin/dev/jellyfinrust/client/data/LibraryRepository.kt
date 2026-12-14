package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.Fields
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.JellyfinApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer

data class LatestRow(val library: BaseItemDto, val items: List<BaseItemDto>)

/** The web home's sections: My Media, Continue Watching, Next Up, then Recently Added per library. */
data class HomeData(
    val resume: List<BaseItemDto>,
    val latest: List<LatestRow>,
    val libraries: List<BaseItemDto> = emptyList(),
    val nextUp: List<BaseItemDto> = emptyList(),
)

/** What the home screen needs. */
fun interface HomeSource {
    suspend fun home(): HomeData
}

/** One page of a library's items. */
fun interface PageSource {
    suspend fun page(libraryId: String, collectionType: String?, startIndex: Int, limit: Int): ItemsResult
}

/** Some items again, as a library page has them, to refresh them in place. */
fun interface ItemsByIdSource {
    suspend fun itemsByIds(ids: List<String>): List<BaseItemDto>
}

/** One item with its details. */
fun interface ItemSource {
    suspend fun item(id: String): BaseItemDto
}

/** A series, its seasons and their episodes. */
interface SeriesSource : ItemSource {
    suspend fun seasons(seriesId: String): List<BaseItemDto>
    /** A page of one season's episodes, or of the whole series when [seasonId] is null. */
    suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult
}

/**
 * Browsing calls. Every call goes through [Connectivity.guard], so a network failure re-checks
 * the server; a rejected token signs out through the API's unauthorized hook. With a [cache], what
 * the server answers is kept on the device and shown when the server can't be reached.
 */
class LibraryRepository(
    private val api: JellyfinApi,
    private val connectivity: Connectivity,
    private val cache: LibraryCache? = null,
    /** Tells sessions apart: an answer in flight is shared only by callers under the same key (the token). */
    private val sessionKey: () -> String? = { null },
) : HomeSource, PageSource, ItemsByIdSource, SeriesSource {
    /**
     * The libraries this client can browse: movies and shows. The home, the sidebar and the background
     * sync ask at start-up together: calls made while one is in flight share its answer, one request.
     */
    suspend fun libraries(): List<BaseItemDto> {
        while (true) {
            val key = sessionKey()
            val (call, leader) = librariesLock.withLock {
                librariesCall?.takeIf { librariesKey == key }?.let { it to false }
                    ?: (CompletableDeferred<List<BaseItemDto>>().also { librariesCall = it; librariesKey = key } to true)
            }
            if (!leader) {
                try {
                    return call.await()
                } catch (_: LeaderCancelled) {
                    // Only matters on a multi-threaded dispatcher, where the leader's cleanup may not have run yet:
                    // without it a retry could find the dead call again and spin.
                    // Drop the dead call if it is still the current one, so it can't be found again.
                    withContext(NonCancellable) { librariesLock.withLock { if (librariesCall === call) librariesCall = null } }
                    continue // the caller that was fetching went away: ask again (perhaps as the leader)
                }
            }
            try {
                return fetchLibraries().also { call.complete(it) }
            } catch (e: CancellationException) {
                call.completeExceptionally(LeaderCancelled())
                throw e
            } catch (e: Throwable) {
                call.completeExceptionally(e)
                throw e
            } finally {
                withContext(NonCancellable) { librariesLock.withLock { if (librariesCall === call) librariesCall = null } }
            }
        }
    }

    private val librariesLock = Mutex()
    private var librariesCall: CompletableDeferred<List<BaseItemDto>>? = null
    private var librariesKey: String? = null

    private class LeaderCancelled : Exception()

    private suspend fun fetchLibraries(): List<BaseItemDto> = saved("views", ITEM_LIST, { it }) {
        api.userViews().filter { it.collectionType in BROWSABLE }.distinctBy { it.id }
    }

    /**
     * Fetches through [Connectivity.guard] and keeps the answer under [key]. Known to be offline, the
     * kept answer is used without trying the server; when the server can't be reached or fails
     * (5xx), the kept answer stands in. Anything else (signed out, not found) is passed on.
     */
    private suspend fun <T> saved(key: String, serializer: KSerializer<T>, items: (T) -> List<BaseItemDto>, load: suspend () -> T): T {
        val cache = cache ?: return connectivity.guard { load() }
        if (connectivity.state.value == ConnectionState.Offline) cache.read(key, serializer)?.let { return it }
        val fresh = try {
            connectivity.guard { load() }
        } catch (e: ApiException.Network) {
            return cache.read(key, serializer) ?: throw e
        } catch (e: ApiException.Http) {
            if (e.status < 500) throw e
            return cache.read(key, serializer) ?: throw e
        }
        cache.write(key, serializer, fresh, items(fresh))
        return fresh
    }

    override suspend fun home(): HomeData = coroutineScope {
        val resume = async { attempt { saved("resume", ITEM_LIST, { it }) { api.resume() } } }
        val nextUp = async { attempt { saved("nextUp", ITEM_LIST, { it }) { api.nextUp() } } }
        // A broken library list leaves out the rows; offline or signed out still fails the screen.
        val libraries = attempt { libraries() }
        val latest = libraries.getOrDefault(emptyList()).map { library ->
            async { library to attempt { saved("latest:${library.id}", ITEM_LIST, { it }) { latest(library) } } }
        }.awaitAll()
        val resumeResult = resume.await()
        // Only what the app can open, and once each: rows key on item ids.
        fun shown(items: Result<List<BaseItemDto>>) = items.getOrDefault(emptyList()).filter { it.isOpenable() }.distinctBy { it.id }
        val resumed = shown(resumeResult)
        val home = HomeData(
            resumed,
            latest.map { (library, items) -> LatestRow(library, shown(items)) }.filter { it.items.isNotEmpty() },
            libraries = libraries.getOrDefault(emptyList()),
            // An episode already in Continue Watching isn't repeated, as on the web.
            nextUp = shown(nextUp.await()).filter { next -> resumed.none { it.id == next.id } },
        )
        // Nothing to show because calls failed is an error with Retry, not an empty server.
        val failure = (listOf(resumeResult, libraries) + latest.map { it.second }).firstNotNullOfOrNull { it.exceptionOrNull() }
        if (failure != null && home.resume.isEmpty() && home.latest.isEmpty()) throw failure
        home
    }

    /**
     * What a library shows as recently added. A shows library lists its newest series, as the web does:
     * rust-impl's Latest answers episodes, so a row of them repeated one series' poster.
     */
    private suspend fun latest(library: BaseItemDto): List<BaseItemDto> =
        if (library.collectionType == "tvshows") {
            api.items(library.id, listOf("Series"), 0, LATEST_LIMIT, listOf("ProductionYear"), "DateCreated", "Descending").items
        } else {
            api.latest(library.id, LATEST_LIMIT)
        }

    /** One broken row is left out; offline or signed out still fails the whole screen. */
    private suspend fun attempt(load: suspend () -> List<BaseItemDto>): Result<List<BaseItemDto>> = try {
        Result.success(load())
    } catch (e: ApiException) {
        if (e is ApiException.Network || e is ApiException.Unauthorized) throw e
        Result.failure(e)
    }

    override suspend fun page(libraryId: String, collectionType: String?, startIndex: Int, limit: Int): ItemsResult =
        saved("page:$libraryId:$collectionType:$startIndex:$limit", ItemsResult.serializer(), { it.items }) {
            val type = if (collectionType == "tvshows") "Series" else "Movie"
            api.items(libraryId, listOf(type), startIndex, limit, Fields.GRID)
        }

    /**
     * One Ids request, kept to the items asked for: a server that ignores `Ids` lists others
     * instead (capped by its `Limit`). Any still missing are fetched one at a time; one deleted
     * since (404) is left out.
     */
    override suspend fun itemsByIds(ids: List<String>): List<BaseItemDto> = connectivity.guard {
        val wanted = ids.toSet()
        val listed = api.itemsByIds(ids, Fields.GRID).items.filter { it.id in wanted }.distinctBy { it.id }
        val found = listed.mapTo(HashSet()) { it.id }
        listed + ids.distinct().filter { it !in found }.mapNotNull { id ->
            try {
                api.item(id)
            } catch (_: ApiException.NotFound) {
                null
            }
        }
    }

    /** Offline, an item comes from the last list that held it when it was never opened itself. */
    override suspend fun item(id: String): BaseItemDto =
        saved(LibraryCache.itemKey(id), BaseItemDto.serializer(), { emptyList() }) { api.item(id) }

    override suspend fun seasons(seriesId: String): List<BaseItemDto> =
        saved("seasons:$seriesId", ITEM_LIST, { it }) { api.seasons(seriesId) }

    override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult =
        saved("episodes:$seriesId:$seasonId:$startIndex:$limit", ItemsResult.serializer(), { it.items }) {
            api.episodePage(seriesId, seasonId, startIndex, limit)
        }

    /** How many episodes of a series can be downloaded, by the rule the download queue uses. */
    suspend fun episodeCount(seriesId: String): Int = connectivity.guard { api.downloadableEpisodeIds(seriesId).size }

    /** The episodes a season lists (specials included) that can be downloaded, as "Download season" queues them. */
    suspend fun seasonEpisodeIds(seriesId: String, seasonId: String): Set<String> =
        connectivity.guard { api.downloadableEpisodeIds(seriesId, seasonId) }

    companion object {
        const val PAGE_SIZE = 50
        private const val LATEST_LIMIT = 16
        /** A series screen's page of episodes. */
        const val EPISODE_PAGE_SIZE = 100
        private val BROWSABLE = setOf("movies", "tvshows")
        private val ITEM_LIST = ListSerializer(BaseItemDto.serializer())
    }
}

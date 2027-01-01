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
import kotlinx.io.IOException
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

/** One page of a library's items as last seen from the server, or null when it isn't saved. Never asks the server. */
fun interface SavedPageSource {
    suspend fun savedPage(libraryId: String, collectionType: String?, startIndex: Int, limit: Int): ItemsResult?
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

/** What the device keeps of the library, read without asking the server. Null where nothing is saved. */
interface SavedLibrary {
    suspend fun home(): HomeData?
    suspend fun item(id: String): BaseItemDto?
    suspend fun seasons(seriesId: String): List<BaseItemDto>?
    /** A page as [SeriesSource.episodePage] asks for it. */
    suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult?

    /** Keeps nothing. */
    object None : SavedLibrary {
        override suspend fun home(): HomeData? = null
        override suspend fun item(id: String): BaseItemDto? = null
        override suspend fun seasons(seriesId: String): List<BaseItemDto>? = null
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult? = null
    }
}

/**
 * Browsing calls. Every call goes through [Connectivity.guard], so a network failure re-checks
 * the server; a rejected token signs out through the API's unauthorized hook. With a [cache], what
 * the server answers is kept on the device and shown when the server can't be reached.
 *
 * A screen that shows the saved copy first reads [saved], then asks [fromServer] (or [home]), which
 * fail when the server does, so the screen knows that what it shows is still the saved copy.
 */
class LibraryRepository(
    private val api: JellyfinApi,
    private val connectivity: Connectivity,
    private val cache: LibraryCache? = null,
    /** Tells sessions apart: an answer in flight is shared only by callers under the same key (the token). */
    private val sessionKey: () -> String? = { null },
) : HomeSource, PageSource, SavedPageSource, ItemsByIdSource, SeriesSource {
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
                    // Drop the dead call if it is still the current one, so a retry can't find it again and spin.
                    // Only matters on a multi-threaded dispatcher, where the leader's cleanup may not have run yet.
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

    /**
     * [Connectivity.check], for a refresh. A [libraries] call from before it may still hang on a dead
     * connection: once the server has answered, the next caller asks anew instead of waiting for it.
     */
    suspend fun checkServer(): Boolean = connectivity.check().also { reachable ->
        if (reachable) librariesLock.withLock { librariesCall = null }
    }

    private suspend fun fetchLibraries(): List<BaseItemDto> = answer(viewsCall())

    /** One request whose answer is kept under [key], with the [items] it holds. */
    private inner class Call<T>(
        val key: String,
        val serializer: KSerializer<T>,
        val items: (T) -> List<BaseItemDto>,
        /** Reads the kept answer; null when there is none. */
        val kept: suspend () -> T? = { cache?.read(key, serializer) },
        val isKept: suspend () -> Boolean = { cache?.has(key) == true },
        val load: suspend () -> T,
    )

    private fun list(key: String, load: suspend () -> List<BaseItemDto>) = Call(key, ITEM_LIST, { it }, load = load)
    private fun viewsCall() = list("views") { api.userViews().filter { it.collectionType in BROWSABLE }.distinctBy { it.id } }
    private fun resumeCall() = list("resume") { api.resume() }
    private fun nextUpCall() = list("nextUp") { api.nextUp() }
    private fun latestCall(library: BaseItemDto) = list("latest:${library.id}") { latest(library) }
    /** Kept apart from the copies lists hold, which come without the overview and would replace it. */
    private fun itemCall(id: String) = Call(
        detailsKey(id), BaseItemDto.serializer(), { listOf(it) },
        kept = { keptItem(id) },
        isKept = { cache != null && (cache.has(detailsKey(id)) || cache.has(LibraryCache.itemKey(id))) },
    ) { api.item(id) }
    private fun seasonsCall(seriesId: String) = list("seasons:$seriesId") { api.seasons(seriesId) }
    private fun episodesCall(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
        "episodes:$seriesId:$seasonId:$startIndex:$limit".let { key ->
            Call(key, ItemsResult.serializer(), { it.items }, kept = { keptPage(key) }) { api.episodePage(seriesId, seasonId, startIndex, limit) }
        }

    /** A page as last seen, with later watch states: what was watched since is fetched again on its own (itemsByIds), not with its page. */
    private suspend fun keptPage(key: String): ItemsResult? =
        cache?.read(key, ItemsResult.serializer())?.let { it.copy(items = cache.withLaterWatchState(key, it.items)) }

    /**
     * An item as last opened, with the watch state of the last answer that held it (never older, as
     * opening it writes both); the copy from a list when it was never opened itself.
     */
    private suspend fun keptItem(id: String): BaseItemDto? {
        val listed = cache?.read(LibraryCache.itemKey(id), BaseItemDto.serializer())
        val opened = cache?.read(detailsKey(id), BaseItemDto.serializer()) ?: return listed
        return opened.copy(userData = listed?.userData ?: opened.userData)
    }

    /** Fetches through [Connectivity.guard] and keeps the answer. */
    private suspend fun <T> fetch(call: Call<T>): T {
        val fresh = connectivity.guard { call.load() }
        cache?.write(call.key, call.serializer, fresh, call.items(fresh))
        return fresh
    }

    /**
     * The server's answer, or the kept one: at once, without trying the server, when it is known to
     * be offline, and when it can't be reached or fails (5xx). Anything else (signed out, not found)
     * is passed on.
     */
    private suspend fun <T> answer(call: Call<T>): T {
        if (connectivity.state.value == ConnectionState.Offline) call.kept()?.let { return it }
        return try {
            fetch(call)
        } catch (e: ApiException) {
            if (!e.serverDown()) throw e
            call.kept() ?: throw e
        }
    }

    /**
     * The server's answer only. Known to be offline, with a kept answer for the screen to show, the
     * server isn't tried: each request to a dead address holds a connection until it times out.
     */
    private suspend fun <T> fresh(call: Call<T>): T {
        if (connectivity.state.value == ConnectionState.Offline && call.isKept()) throw ApiException.Network(NotAsked())
        return fetch(call)
    }

    private class NotAsked : IOException("Known to be offline")

    private fun ApiException.serverDown() = this is ApiException.Network || (this is ApiException.Http && status >= 500)

    /** The saved copy of what the screens show. */
    val saved: SavedLibrary = object : SavedLibrary {
        override suspend fun home(): HomeData? {
            val libraries = viewsCall().kept().orEmpty()
            val home = homeOf(
                resumeCall().kept().orEmpty(), nextUpCall().kept().orEmpty(), libraries,
                libraries.map { it to latestCall(it).kept().orEmpty() },
            )
            return home.takeIf { it.resume.isNotEmpty() || it.nextUp.isNotEmpty() || it.latest.isNotEmpty() }
        }
        override suspend fun item(id: String) = itemCall(id).kept()
        override suspend fun seasons(seriesId: String) = seasonsCall(seriesId).kept()
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
            episodesCall(seriesId, seasonId, startIndex, limit).kept()
    }

    /** The same calls as the repository's own, but failing when the server does instead of giving the saved copy. */
    val fromServer: SeriesSource = object : SeriesSource {
        override suspend fun item(id: String) = fresh(itemCall(id))
        override suspend fun seasons(seriesId: String) = fresh(seasonsCall(seriesId))
        override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int) =
            fresh(episodesCall(seriesId, seasonId, startIndex, limit))
    }

    /** A home row: what the server answered, or with a [failure] the saved copy (empty when there is none). */
    private class Row(val items: List<BaseItemDto>, val failure: ApiException? = null)

    /**
     * Fails when the server answered no row at all, or wasn't asked for one (it turned out to be back
     * while the others were asked for); a row that failed alone is the saved one, or left out.
     */
    override suspend fun home(): HomeData = coroutineScope {
        val resume = async { row(resumeCall()) }
        val nextUp = async { row(nextUpCall()) }
        // A broken library list leaves out the rows; offline or signed out still fails the screen.
        val libraries = attempt { libraries() }
        val latest = libraries.getOrDefault(emptyList()).map { library -> async { library to row(latestCall(library)) } }.awaitAll()
        val rows = listOf(resume.await(), nextUp.await()) + latest.map { it.second }
        rows.firstOrNull { it.failure?.cause is NotAsked }?.let { throw it.failure!! }
        if (rows.all { it.failure != null }) throw rows.first().failure!!
        val home = homeOf(
            resume.await().items, nextUp.await().items, libraries.getOrDefault(emptyList()),
            latest.map { (library, row) -> library to row.items },
        )
        // Nothing to show because calls failed is an error with Retry, not an empty server.
        val failure = resume.await().failure ?: libraries.exceptionOrNull() ?: latest.firstNotNullOfOrNull { it.second.failure }
        if (failure != null && home.resume.isEmpty() && home.latest.isEmpty()) throw failure
        home
    }

    private fun homeOf(
        resume: List<BaseItemDto>, nextUp: List<BaseItemDto>, libraries: List<BaseItemDto>, latest: List<Pair<BaseItemDto, List<BaseItemDto>>>,
    ): HomeData {
        // Only what the app can open, and once each: rows key on item ids.
        fun shown(items: List<BaseItemDto>) = items.filter { it.isOpenable() }.distinctBy { it.id }
        val resumed = shown(resume)
        return HomeData(
            resumed,
            latest.map { (library, items) -> LatestRow(library, shown(items)) }.filter { it.items.isNotEmpty() },
            libraries = libraries,
            // An episode already in Continue Watching isn't repeated, as on the web.
            nextUp = shown(nextUp).filter { next -> resumed.none { it.id == next.id } },
        )
    }

    /** One broken row is left out; offline with no saved row, or signed out, still fails the whole screen. */
    private suspend fun row(call: Call<List<BaseItemDto>>): Row = try {
        Row(fresh(call))
    } catch (e: ApiException) {
        val kept = if (e.serverDown()) call.kept() else null
        if (kept == null && (e is ApiException.Network || e is ApiException.Unauthorized)) throw e
        Row(kept.orEmpty(), e)
    }

    private suspend fun attempt(load: suspend () -> List<BaseItemDto>): Result<List<BaseItemDto>> = try {
        Result.success(load())
    } catch (e: ApiException) {
        if (e is ApiException.Network || e is ApiException.Unauthorized) throw e
        Result.failure(e)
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

    private fun pageCall(libraryId: String, collectionType: String?, startIndex: Int, limit: Int) =
        pageKey(libraryId, collectionType, startIndex, limit).let { key ->
            Call(key, ItemsResult.serializer(), { it.items }, kept = { keptPage(key) }) {
                val type = if (collectionType == "tvshows") "Series" else "Movie"
                api.items(libraryId, listOf(type), startIndex, limit, Fields.GRID)
            }
        }

    override suspend fun page(libraryId: String, collectionType: String?, startIndex: Int, limit: Int): ItemsResult =
        answer(pageCall(libraryId, collectionType, startIndex, limit))

    /** [page] for a refresh: always asks the server, and fails when it does instead of giving the saved copy. */
    val pageFromServer = PageSource { libraryId, collectionType, startIndex, limit -> fetch(pageCall(libraryId, collectionType, startIndex, limit)) }

    /** [page] as [fromServer] makes its calls: never gives the saved copy, and skips a server known to be offline when a copy is saved. */
    val freshPage = PageSource { libraryId, collectionType, startIndex, limit -> fresh(pageCall(libraryId, collectionType, startIndex, limit)) }

    override suspend fun savedPage(libraryId: String, collectionType: String?, startIndex: Int, limit: Int): ItemsResult? =
        pageCall(libraryId, collectionType, startIndex, limit).kept()

    private fun pageKey(libraryId: String, collectionType: String?, startIndex: Int, limit: Int) =
        "page:$libraryId:$collectionType:$startIndex:$limit"

    /**
     * One Ids request, kept to the items asked for: a server that ignores `Ids` lists others
     * instead (capped by its `Limit`). Any still missing are fetched one at a time; one deleted
     * since (404) is left out.
     */
    override suspend fun itemsByIds(ids: List<String>): List<BaseItemDto> = fetchByIds(ids).also { cache?.writeWatchState(it) }

    private suspend fun fetchByIds(ids: List<String>): List<BaseItemDto> = connectivity.guard {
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
    override suspend fun item(id: String): BaseItemDto = answer(itemCall(id))

    override suspend fun seasons(seriesId: String): List<BaseItemDto> = answer(seasonsCall(seriesId))

    override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult =
        answer(episodesCall(seriesId, seasonId, startIndex, limit))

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
        private fun detailsKey(id: String) = "details:$id"
        private val ITEM_LIST = ListSerializer(BaseItemDto.serializer())
    }
}

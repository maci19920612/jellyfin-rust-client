package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.Fields
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.JellyfinApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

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
 * the server; a rejected token signs out through the API's unauthorized hook.
 */
class LibraryRepository(
    private val api: JellyfinApi,
    private val connectivity: Connectivity,
) : HomeSource, PageSource, ItemsByIdSource, SeriesSource {
    /** The libraries this client can browse: movies and shows. */
    suspend fun libraries(): List<BaseItemDto> = connectivity.guard {
        api.userViews().filter { it.collectionType in BROWSABLE }.distinctBy { it.id }
    }

    override suspend fun home(): HomeData = coroutineScope {
        val resume = async { attempt { connectivity.guard { api.resume() } } }
        val nextUp = async { attempt { connectivity.guard { api.nextUp() } } }
        // A broken library list leaves out the rows; offline or signed out still fails the screen.
        val libraries = attempt { libraries() }
        val latest = libraries.getOrDefault(emptyList()).map { library ->
            async { library to attempt { connectivity.guard { api.latest(library.id) } } }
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

    /** One broken row is left out; offline or signed out still fails the whole screen. */
    private suspend fun attempt(load: suspend () -> List<BaseItemDto>): Result<List<BaseItemDto>> = try {
        Result.success(load())
    } catch (e: ApiException) {
        if (e is ApiException.Network || e is ApiException.Unauthorized) throw e
        Result.failure(e)
    }

    override suspend fun page(libraryId: String, collectionType: String?, startIndex: Int, limit: Int): ItemsResult =
        connectivity.guard {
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

    override suspend fun item(id: String): BaseItemDto = connectivity.guard { api.item(id) }

    override suspend fun seasons(seriesId: String): List<BaseItemDto> = connectivity.guard { api.seasons(seriesId) }

    override suspend fun episodePage(seriesId: String, seasonId: String?, startIndex: Int, limit: Int): ItemsResult =
        connectivity.guard { api.episodePage(seriesId, seasonId, startIndex, limit) }

    /** How many episodes of a series can be downloaded, by the rule the download queue uses. */
    suspend fun episodeCount(seriesId: String): Int = connectivity.guard { api.downloadableEpisodeIds(seriesId).size }

    /** The episodes a season lists (specials included) that can be downloaded, as "Download season" queues them. */
    suspend fun seasonEpisodeIds(seriesId: String, seasonId: String): Set<String> =
        connectivity.guard { api.downloadableEpisodeIds(seriesId, seasonId) }

    companion object {
        const val PAGE_SIZE = 50
        private val BROWSABLE = setOf("movies", "tvshows")
    }
}

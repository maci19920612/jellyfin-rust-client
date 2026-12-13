package dev.jellyfinrust.client.ui.downloads

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.data.db.OfflineContainerEntity
import dev.jellyfinrust.client.download.DownloadsSource
import dev.jellyfinrust.client.download.StoredItem
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlin.coroutines.CoroutineContext

data class SeasonGroup(val container: OfflineContainerEntity?, val episodes: List<DownloadEntity>) {
    /** The season all [episodes] share, or null for episodes the server put in no season. */
    val seasonId: String? get() = episodes.firstOrNull()?.seasonId

    /** The season's name, or one made from the episodes' season number when its own row is missing. */
    val title: String get() = container?.title
        ?: episodes.firstOrNull()?.takeIf { seasonId != null && it.sortKey >= 10_000 }?.let { "Season ${it.sortKey / 10_000}" }
        ?: "Episodes"
}

data class SeriesGroup(val container: OfflineContainerEntity, val seasons: List<SeasonGroup>) {
    val episodes: List<DownloadEntity> get() = seasons.flatMap { it.episodes }
}

data class DownloadsState(
    /** Queued, downloading, paused and failed rows, in queue order. */
    val active: List<DownloadEntity> = emptyList(),
    val movies: List<DownloadEntity> = emptyList(),
    val series: List<SeriesGroup> = emptyList(),
    /** Saved poster paths by item id, for finished items and the shows they belong to. */
    val posters: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = active.isEmpty() && movies.isEmpty() && series.isEmpty()
}

/**
 * Splits rows into in-progress, movies and shows. A show lists only its finished episodes, grouped
 * by season in episode order; shows and movies are sorted by title. An episode the server gave no
 * series is listed with the movies, so it can still be played and deleted on its own.
 */
fun groupDownloads(rows: List<DownloadEntity>, containers: List<OfflineContainerEntity>): DownloadsState {
    val active = rows.filter { it.state != DownloadState.Done }.sortedWith(compareBy({ it.createdAt }, { it.sortKey }))
    val done = rows.filter { it.state == DownloadState.Done }
    val (inShows, standalone) = done.partition { it.kind == "Episode" && it.seriesId != null }
    val movies = standalone.sortedBy { it.title.lowercase() }
    val byId = containers.associateBy { it.itemId }
    val series = inShows.groupBy { it.seriesId!! }.map { (seriesId, episodes) ->
        val seasons = episodes.groupBy { it.seasonId }
            .map { (seasonId, list) -> SeasonGroup(seasonId?.let(byId::get), list.sortedBy { it.sortKey }) }
            .sortedBy { it.episodes.first().sortKey }
        SeriesGroup(byId[seriesId] ?: missingSeries(seriesId, episodes.first()), seasons)
    }.sortedBy { it.container.title.lowercase() }
    return DownloadsState(active, movies, series)
}

/** A stand-in when a show's own row is missing, named from an episode's saved metadata. */
private fun missingSeries(seriesId: String, episode: DownloadEntity): OfflineContainerEntity {
    val name = try {
        ApiJson.decodeFromString(StoredItem.serializer(), episode.metadataJson).item.seriesName
    } catch (_: Exception) {
        null
    }
    return OfflineContainerEntity(
        itemId = seriesId, serverId = episode.serverId, userId = episode.userId, kind = "Series", seriesId = null,
        title = name ?: "Unknown show", sortKey = 0, metadataJson = "{}", createdAt = 0,
    )
}

/**
 * The Downloads screen. Grouping and the poster lookups (which read the disk) run on [work]; each
 * poster is looked up once, not again on every progress update.
 */
class DownloadsModel(
    private val source: DownloadsSource,
    context: CoroutineContext = Dispatchers.Main,
    work: CoroutineContext = Dispatchers.Default,
) : ScreenModel(context) {
    private val posterCache = mutableMapOf<String, String?>() // touched only by the flow below, one update at a time
    private var finishedIds = emptySet<String>()

    val state: StateFlow<Loadable<DownloadsState>> =
        combine(source.downloads(), source.containers()) { rows, containers -> withPosters(groupDownloads(rows, containers)) }
            .flowOn(work)
            .map { Loadable.Ready(it) }
            .stateIn(scope, SharingStarted.Eagerly, Loadable.Loading)

    private val expandedSeries = MutableStateFlow(emptySet<String>())
    val expanded: StateFlow<Set<String>> = expandedSeries.asStateFlow()

    fun toggleSeries(seriesId: String) {
        expandedSeries.update { if (seriesId in it) it - seriesId else it + seriesId }
    }

    private fun withPosters(state: DownloadsState): DownloadsState {
        // Posters are saved before a download is marked done, so finished items are all there is to look for.
        val ids = buildSet {
            state.movies.forEach { add(it.itemId) }
            for (group in state.series) {
                add(group.container.itemId)
                for (season in group.seasons) {
                    season.container?.let { add(it.itemId) }
                    season.episodes.forEach { add(it.itemId) }
                }
            }
        }
        posterCache.keys.retainAll(ids) // a deleted and downloaded-again item is looked up afresh
        // A show's and a season's posters are shared: one an episode couldn't save, a later episode's download
        // may. Each saves them before it is done, so the misses are looked up again when another one finishes
        // (not on every progress update).
        val finished = buildSet {
            state.movies.forEach { add(it.itemId) }
            state.series.forEach { group -> group.episodes.forEach { add(it.itemId) } }
        }
        if (finished != finishedIds) {
            finishedIds = finished
            posterCache.values.removeAll { it == null }
        }
        for (id in ids) if (id !in posterCache) posterCache[id] = source.localImage(id)
        return state.copy(posters = ids.mapNotNull { id -> posterCache[id]?.let { id to it } }.toMap())
    }
}

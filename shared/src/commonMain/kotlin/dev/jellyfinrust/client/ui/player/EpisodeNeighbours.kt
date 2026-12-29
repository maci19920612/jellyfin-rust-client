package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.ui.details.episodeLabel
import dev.jellyfinrust.client.data.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** An episode the player can jump to, with the label its button's description shows. */
data class EpisodeLink(val id: String, val label: String)

/** The episodes around the playing one, in play order across seasons. */
data class EpisodeNeighbours(val previous: EpisodeLink?, val next: EpisodeLink?, val first: EpisodeLink?) {
    companion object {
        val None = EpisodeNeighbours(null, null, null)
    }
}

/**
 * Finds the episodes before and after [current] among [episodes] (a whole series, in any order),
 * as the web player does: ordered by season, then number, then name; specials (season 0) only
 * count when the playing episode is one itself. An episode that isn't listed has no neighbours.
 */
fun episodeNeighbours(episodes: List<BaseItemDto>, current: BaseItemDto): EpisodeNeighbours {
    val includeSpecials = current.parentIndexNumber == 0
    val ordered = episodes
        .filter { includeSpecials || it.parentIndexNumber != 0 }
        .sortedWith(compareBy({ it.parentIndexNumber ?: 0 }, { it.indexNumber ?: 0 }, { it.name.lowercase() }))
    val position = ordered.indexOfFirst { it.id == current.id }
    fun link(item: BaseItemDto?) = item?.let { EpisodeLink(it.id, episodeLabel(it)) }
    if (position < 0) return EpisodeNeighbours(null, null, link(ordered.firstOrNull()))
    return EpisodeNeighbours(link(ordered.getOrNull(position - 1)), link(ordered.getOrNull(position + 1)), link(ordered.firstOrNull()))
}

/**
 * Where the player looks for the episodes around the playing one: the server's list of the
 * series while it can be reached, and only what is downloaded while it can't, since nothing else
 * can be played then. An episode that plays without being downloaded comes from the server, so the
 * server is asked for its neighbours even while it seems away. When the server fails, the downloads
 * answer only if they know an episode after the playing one. Otherwise the lookup has failed
 * ([SeriesListFailed]), and has not found that nothing follows.
 */
class SeriesEpisodes(
    private val fromServer: suspend (seriesId: String) -> List<BaseItemDto>,
    private val downloaded: suspend (seriesId: String) -> List<BaseItemDto>,
) {
    suspend operator fun invoke(item: BaseItemDto, offline: Boolean): List<BaseItemDto> {
        val seriesId = item.seriesId ?: return emptyList()
        if (offline) downloaded(seriesId).takeIf { list -> list.any { it.id == item.id } }?.let { return it }
        return try {
            fromServer(seriesId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The server went away meanwhile.
            val onDevice = downloaded(seriesId)
            if (episodeNeighbours(onDevice, item).next != null) onDevice else throw SeriesListFailed(onDevice, e)
        }
    }
}

/** The server couldn't list the series, and what is [downloaded] has nothing after the playing episode; it may have the one before. */
class SeriesListFailed(val downloaded: List<BaseItemDto>, cause: Exception) : Exception(cause.message, cause)

/** Whether the server can't be reached, changing only when that does (Unknown to Online is no change). */
fun offlineFlag(state: Flow<ConnectionState>): Flow<Boolean> = state.map { it == ConnectionState.Offline }.distinctUntilChanged()

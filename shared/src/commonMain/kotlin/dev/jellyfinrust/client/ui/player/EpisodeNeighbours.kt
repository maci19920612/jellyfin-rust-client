package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.ui.details.episodeLabel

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

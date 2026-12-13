package dev.jellyfinrust.client.ui.navigation

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.isOpenable

/** The screen that opens [item], or null for kinds the app has no screen for (collections, folders). */
fun routeFor(item: BaseItemDto): Route? = if (!item.isOpenable()) null else when (item.type) {
    "Movie", "Video" -> Route.Movie(item.id)
    "Series" -> Route.Series(item.id)
    "Season" -> item.seriesId?.let { Route.Series(it, seasonId = item.id) }
    "Episode" -> Route.Player(item.id)
    else -> null
}

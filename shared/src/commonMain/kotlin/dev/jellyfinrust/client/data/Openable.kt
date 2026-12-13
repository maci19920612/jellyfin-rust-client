package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto

/** Whether the app has a screen for this item; collections, folders and the like have none. */
fun BaseItemDto.isOpenable(): Boolean = when (type) {
    "Movie", "Video", "Series", "Episode" -> true
    "Season" -> seriesId != null
    else -> false
}

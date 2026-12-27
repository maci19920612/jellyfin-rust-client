package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.lazy.grid.LazyGridState
import dev.jellyfinrust.client.api.BaseItemDto

/**
 * The grid's posters as shown: offline, the [available] ones first, under a heading of their own, then the
 * [rest] under another. With none available (online, or nothing downloaded) there are no headings, only the rest.
 */
data class LibraryGroups(val available: List<BaseItemDto>, val rest: List<BaseItemDto>) {
    /** The grid index of the first of [rest]. */
    val restStart: Int get() = when {
        available.isEmpty() -> 0
        rest.isEmpty() -> 1 + available.size
        else -> 2 + available.size
    }

    /** Posters and headings. */
    val size: Int get() = restStart + rest.size
}

/** Each item once: an available one is taken out of its usual place, and may be on a page the grid hasn't loaded. */
fun LibraryState.groups(): LibraryGroups {
    if (available.isEmpty()) return LibraryGroups(emptyList(), items)
    val loaded = items.associateBy { it.id }
    val ids = available.mapTo(HashSet()) { it.id }
    // The loaded copy has the newer watch state (see LibraryModel.onShown).
    return LibraryGroups(available.map { loaded[it.id] ?: it }, items.filter { it.id !in ids })
}

/** What a grid cell is, as its content type. */
enum class LibraryCell { Heading, Available, Rest }

/** A poster on screen: its item, the group it was laid out in, and its distance from the top. */
data class ShownPoster(val id: String, val cell: LibraryCell, val top: Int)

/**
 * The grid index to show at which distance from the top, so that the view stays in place when the groups
 * change to [groups]. The grid would follow its first item on its own, but that may be one that moved up
 * into the available group: the first one that stays in its group is kept in place instead. Only if there is
 * none is an item followed to its new place. Null when nothing shown is left.
 */
fun keptPlace(shown: List<ShownPoster>, groups: LibraryGroups): Pair<Int, Int>? {
    val places = HashMap<String, Pair<LibraryCell, Int>>()
    groups.available.forEachIndexed { i, item -> places[item.id] = LibraryCell.Available to 1 + i }
    groups.rest.forEachIndexed { i, item -> places[item.id] = LibraryCell.Rest to groups.restStart + i }
    val kept = shown.firstOrNull { places[it.id]?.first == it.cell } ?: shown.firstOrNull { it.id in places } ?: return null
    return places.getValue(kept.id).second to kept.top
}

/** Call when the groups have changed, before the grid is laid out with them. At the very top it stays there, where the available group appears. */
fun LazyGridState.keepPlace(groups: LibraryGroups) {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return requestScrollToItem(0)
    val shown = layoutInfo.visibleItemsInfo.mapNotNull { info ->
        val cell = info.contentType as? LibraryCell ?: return@mapNotNull null
        if (cell == LibraryCell.Heading) null else ShownPoster(info.key as String, cell, info.offset.y)
    }
    val (index, top) = keptPlace(shown, groups) ?: return
    requestScrollToItem(index, -top)
}

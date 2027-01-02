package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult

/** A list after adding one page: repeats dropped, the server offset of the next page, and whether that was all. */
data class Paged(val items: List<BaseItemDto>, val nextStart: Int, val endReached: Boolean)

/**
 * Adds [page], fetched at server offset [start] with [limit], to [items]. Offset paging can repeat
 * an item when the list changes between requests, and lists key on ids, so repeats are dropped.
 * The end is an empty page, the known total reached, or (with no total) a short page.
 */
fun appendPage(items: List<BaseItemDto>, page: ItemsResult, start: Int, limit: Int): Paged {
    val seen = items.mapTo(HashSet()) { it.id }
    return Paged(items + page.items.filter { seen.add(it.id) }, start + page.items.size, page.isLast(start, limit))
}

/** Whether nothing follows this page, fetched at server offset [start] with [limit]: see [appendPage]. */
internal fun ItemsResult.isLast(start: Int, limit: Int): Boolean =
    items.isEmpty() || (totalRecordCount?.let { start + items.size >= it } ?: (items.size < limit))

/** Pages in a row that may add nothing before the list counts as complete (a server ignoring StartIndex). */
private const val MAX_PAGES_OF_REPEATS = 2

/**
 * Fetches from [start] until a page adds something to [items] or the end is reached. A page of
 * only repeats gives a list nothing to react to, so fetching on is what keeps paging moving; after
 * [MAX_PAGES_OF_REPEATS] such pages in a row the list is taken as complete.
 */
suspend fun fetchUntilNew(items: List<BaseItemDto>, start: Int, limit: Int, fetch: suspend (start: Int) -> ItemsResult): Paged {
    var current = Paged(items, start, endReached = false)
    var repeats = 0
    do {
        val before = current.items.size
        current = appendPage(current.items, fetch(current.nextStart), current.nextStart, limit)
        if (current.items.size == before) repeats++
        if (repeats >= MAX_PAGES_OF_REPEATS) current = current.copy(endReached = true)
    } while (!current.endReached && current.items.size == before)
    return current
}

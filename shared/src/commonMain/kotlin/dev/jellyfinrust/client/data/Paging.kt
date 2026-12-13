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
    val nextStart = start + page.items.size
    val total = page.totalRecordCount
    val end = page.items.isEmpty() || (total != null && nextStart >= total) || (total == null && page.items.size < limit)
    val seen = items.mapTo(HashSet()) { it.id }
    return Paged(items + page.items.filter { seen.add(it.id) }, nextStart, end)
}

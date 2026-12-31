package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult

/**
 * The loaded pages of a list by the server offset they came from, so a page shown from the saved
 * copy is replaced by the server's where it stands, and the pages after it stay.
 */
internal class LoadedPages(private val limit: Int) {
    private class Page(val result: ItemsResult, val fresh: Boolean)

    /** By server offset. */
    private val pages = mutableMapOf<Int, Page>()
    private var complete = false

    val isEmpty: Boolean get() = pages.isEmpty()

    /** A page the server just answered ([fresh]), or its saved copy. */
    fun put(start: Int, result: ItemsResult, fresh: Boolean) {
        pages[start] = Page(result, fresh)
    }

    /** Nothing more is to be had, although the last page doesn't say so (a server that repeats itself). */
    fun complete() {
        complete = true
    }

    /** Every page is to be asked for again; they stay until then. */
    fun expire() {
        complete = false
        for ((start, page) in pages.toMap()) pages[start] = Page(page.result, fresh = false)
    }

    /** The offset of the first page in the list that the server is still to be asked for. */
    fun firstToFetch(): Int? {
        if (isEmpty) return 0
        walk { start, page -> if (!page.fresh) return start }
        return null
    }

    /** Changes the items in place. */
    fun update(change: (BaseItemDto) -> BaseItemDto) {
        for ((start, page) in pages.toMap()) pages[start] = Page(page.result.copy(items = page.result.items.map(change)), page.fresh)
    }

    /** All pages as one list, each once: a page behind one that turned out to be the last is left out. */
    fun list(): Paged = walk { _, _ -> }.let { if (complete) it.copy(endReached = true) else it }

    private inline fun walk(visit: (start: Int, page: Page) -> Unit): Paged {
        var paged = Paged(emptyList(), 0, endReached = false)
        while (!paged.endReached) {
            val start = paged.nextStart
            val page = pages[start] ?: break
            visit(start, page)
            paged = appendPage(paged.items, page.result, start, limit)
        }
        return paged
    }
}

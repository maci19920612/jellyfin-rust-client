package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult

/**
 * The loaded pages of a list by the server offset they came from, so a page shown from the saved
 * copy is replaced by the server's where it stands, and the pages after it stay.
 */
internal class LoadedPages(private val limit: Int) {
    /** [pushedOut] is what the page held before the server's answer, and now belongs to the page after it (see [pushedOut]). */
    private class Page(val result: ItemsResult, val fresh: Boolean, val pushedOut: List<BaseItemDto> = emptyList())

    /** By server offset. */
    private val pages = mutableMapOf<Int, Page>()
    private var complete = false
    private var restarts = 0

    val isEmpty: Boolean get() = pages.isEmpty()

    /** There are pages, and none is the server's answer. */
    val onlySaved: Boolean get() = pages.isNotEmpty() && pages.values.none { it.fresh }

    /**
     * A page the server just answered ([fresh]), or its saved copy. An answer with another total than the
     * ones before it means the list changed on the server between them, so an item may have moved over the
     * edge of two pages unseen: those are to be asked for again. At most [MAX_RESTARTS] times in a row, as
     * a server may never agree with itself.
     */
    fun put(start: Int, result: ItemsResult, fresh: Boolean) {
        val before = pages[start]
        pages[start] = Page(result, fresh, if (fresh && before != null) pushedOut(before, result) else emptyList())
        if (!fresh) return
        // This answer says what became of the items pushed to this page.
        pages.entries.firstOrNull { (at, page) -> at + page.result.items.size == start && at != start }
            ?.let { it.setValue(Page(it.value.result, it.value.fresh)) }
        if (result.totalRecordCount == null) return
        val older = pages.filterValues { it.fresh && it.result.totalRecordCount != result.totalRecordCount }
        if (older.isEmpty()) {
            if (firstToFetch() == null) restarts = 0
        } else if (restarts < MAX_RESTARTS) {
            restarts++
            for ((at, page) in older) pages[at] = Page(page.result, fresh = false, page.pushedOut)
        }
    }

    /**
     * The items at the end of [before] that are missing in [now]: new ones earlier in the list pushed them to
     * the next page. What is missing from the middle was removed. With no item in common only a longer list
     * tells that they are still there.
     */
    private fun pushedOut(before: Page, now: ItemsResult): List<BaseItemDto> {
        val ids = now.items.mapTo(HashSet()) { it.id }
        val old = before.result.items + before.pushedOut
        val lastKept = old.indexOfLast { it.id in ids }
        val longer = (now.totalRecordCount ?: 0) > (before.result.totalRecordCount ?: Int.MAX_VALUE)
        return if (lastKept >= 0 || longer) old.drop(lastKept + 1) else emptyList()
    }

    /** Nothing more is to be had, although the last page doesn't say so (a server that repeats itself). */
    fun complete() {
        complete = true
    }

    /** Every page is to be asked for again; they stay until then. */
    fun expire() {
        complete = false
        for ((start, page) in pages.toMap()) pages[start] = Page(page.result, fresh = false, page.pushedOut)
    }

    /** A list that starts over with the server's [first] page; what that pushed out of the first page here stays listed. */
    fun startOver(first: ItemsResult): LoadedPages {
        val next = LoadedPages(limit)
        pages[0]?.let { next.pages[0] = Page(it.result, fresh = false, it.pushedOut) }
        next.put(0, first, fresh = true)
        return next
    }

    /** The offset of the first page in the list that the server is still to be asked for. */
    fun firstToFetch(): Int? {
        if (isEmpty) return 0
        walk { start, page -> if (!page.fresh) return start }
        return null
    }

    /** Changes the items in place. */
    fun update(change: (BaseItemDto) -> BaseItemDto) {
        for ((start, page) in pages.toMap()) {
            pages[start] = Page(page.result.copy(items = page.result.items.map(change)), page.fresh, page.pushedOut.map(change))
        }
    }

    /**
     * All pages as one list, each item once: a page behind one that turned out to be the last is left out.
     * Items pushed out of a page are listed after it until the server has answered the next one.
     */
    fun list(): Paged = walk { _, _ -> }.let { if (complete) it.copy(endReached = true) else it }

    private inline fun walk(visit: (start: Int, page: Page) -> Unit): Paged {
        val items = mutableListOf<BaseItemDto>()
        val seen = HashSet<String>()
        var start = 0
        var end = false
        while (!end) {
            val page = pages[start] ?: break
            visit(start, page)
            page.result.items.filterTo(items) { seen.add(it.id) }
            end = page.result.isLast(start, limit)
            start += page.result.items.size
            if (!end && pages[start]?.fresh != true) page.pushedOut.filterTo(items) { seen.add(it.id) }
        }
        return Paged(items, start, end)
    }

    private companion object {
        const val MAX_RESTARTS = 2
    }
}

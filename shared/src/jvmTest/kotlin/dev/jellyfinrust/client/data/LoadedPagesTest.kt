package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.testing.episode
import kotlin.test.Test
import kotlin.test.assertEquals

class LoadedPagesTest {
    private fun page(ids: IntRange, total: Int?) = ItemsResult(ids.map { episode("e$it") }, total)
    private fun LoadedPages.ids() = list().items.map { it.id.drop(1).toInt() }

    @Test
    fun aPageIsReplacedWhereItStands() {
        val pages = LoadedPages(limit = 2)
        assertEquals(0, pages.firstToFetch())
        pages.put(0, page(1..2, 4), fresh = false)
        pages.put(2, page(3..4, 4), fresh = false)
        assertEquals(0, pages.firstToFetch())
        pages.put(0, page(5..6, 4), fresh = true)
        assertEquals(listOf(5, 6, 3, 4), pages.ids())
        assertEquals(2, pages.firstToFetch())
        pages.put(2, page(7..8, 4), fresh = true)
        assertEquals(null, pages.firstToFetch())
        assertEquals(true, pages.list().endReached)
    }

    @Test
    fun aSeasonThatGotShorterDropsThePagesBehindItsEnd() {
        val pages = LoadedPages(limit = 2)
        pages.put(0, page(1..2, 4), fresh = false)
        pages.put(2, page(3..4, 4), fresh = false)
        pages.put(0, page(1..1, 1), fresh = true)
        assertEquals(listOf(1), pages.ids())
        assertEquals(null, pages.firstToFetch()) // the page behind the end is not asked for
    }

    @Test
    fun aSeasonThatGotLongerHasMore() {
        val pages = LoadedPages(limit = 2)
        pages.put(0, page(1..1, 1), fresh = false)
        assertEquals(true, pages.list().endReached)
        pages.put(0, page(1..2, 5), fresh = true)
        assertEquals(false, pages.list().endReached)
        assertEquals(2, pages.list().nextStart)
    }

    @Test
    fun aServerThatRepeatsItselfIsDoneUntilARefresh() {
        val pages = LoadedPages(limit = 2)
        pages.put(0, page(1..2, null), fresh = true)
        pages.complete()
        assertEquals(true, pages.list().endReached)
        pages.expire()
        assertEquals(false, pages.list().endReached)
        assertEquals(0, pages.firstToFetch())
        assertEquals(listOf(1, 2), pages.ids())
    }

    private fun LoadedPages.putIds(start: Int, ids: List<Int>, total: Int, fresh: Boolean) =
        put(start, ItemsResult(ids.map { episode("e$it") }, total), fresh)

    @Test
    fun itemsPushedToTheNextPageStayListedUntilItIsAnswered() {
        val pages = LoadedPages(limit = 4)
        pages.put(0, page(1..4, 8), fresh = false)
        pages.put(4, page(5..8, 8), fresh = false)
        pages.putIds(0, listOf(90, 1, 2, 3), total = 9, fresh = true) // 90 is new
        assertEquals(listOf(90, 1, 2, 3, 4, 5, 6, 7, 8), pages.ids())
        assertEquals(4, pages.firstToFetch())
        pages.putIds(4, listOf(4, 5, 6, 7), total = 9, fresh = true)
        assertEquals(listOf(90, 1, 2, 3, 4, 5, 6, 7, 8), pages.ids()) // 8 is still to come, on a page that was never loaded
        assertEquals(8, pages.list().nextStart)
        assertEquals(false, pages.list().endReached)
        pages.putIds(8, listOf(8), total = 9, fresh = true)
        assertEquals(listOf(90, 1, 2, 3, 4, 5, 6, 7, 8), pages.ids())
        assertEquals(true, pages.list().endReached)
    }

    @Test
    fun aWholePageOfNewItemsLeavesTheOldOnesListed() {
        val pages = LoadedPages(limit = 2)
        pages.put(0, page(1..2, 4), fresh = false)
        pages.put(2, page(3..4, 4), fresh = false)
        pages.putIds(0, listOf(90, 91), total = 6, fresh = true)
        assertEquals(listOf(90, 91, 1, 2, 3, 4), pages.ids())
    }

    @Test
    fun aRemovedItemGoesAtOnce() {
        val pages = LoadedPages(limit = 4)
        pages.put(0, page(1..4, 8), fresh = false)
        pages.put(4, page(5..8, 8), fresh = false)
        pages.putIds(0, listOf(1, 3, 4, 5), total = 7, fresh = true) // 2 is gone
        assertEquals(listOf(1, 3, 4, 5, 6, 7, 8), pages.ids())
    }

    @Test
    fun aListThatChangedBetweenTwoAnswersIsAskedForAgain() {
        val pages = LoadedPages(limit = 2)
        pages.put(0, page(1..2, 5), fresh = true)
        pages.putIds(2, listOf(4, 5), total = 4, fresh = true) // 1 was removed, and 3 moved to the first page
        assertEquals(0, pages.firstToFetch())
        pages.putIds(0, listOf(2, 3), total = 4, fresh = true)
        assertEquals(null, pages.firstToFetch())
        assertEquals(listOf(2, 3, 4, 5), pages.ids())
    }

    @Test
    fun aServerWhoseTotalsNeverAgreeIsNotAskedForever() {
        val pages = LoadedPages(limit = 2)
        var asked = 0
        pages.put(0, page(1..2, 5), fresh = false)
        pages.put(2, page(3..4, 5), fresh = false)
        while (true) {
            val start = pages.firstToFetch() ?: break
            check(++asked < 20) { "asked forever" }
            pages.put(start, if (start == 0) page(1..2, 6) else page(3..4, 5), fresh = true)
        }
        assertEquals(listOf(1, 2, 3, 4), pages.ids())
    }

    @Test
    fun pushedItemsStayWhenThePagesAreAskedForAgain() {
        val pages = LoadedPages(limit = 4)
        pages.put(0, page(1..4, 8), fresh = false)
        pages.put(4, page(5..8, 8), fresh = false)
        pages.putIds(0, listOf(90, 1, 2, 3), total = 9, fresh = true)
        pages.expire()
        assertEquals(listOf(90, 1, 2, 3, 4, 5, 6, 7, 8), pages.ids())
    }

    @Test
    fun pushedItemsStayWhenAnotherTotalStartsThePagesOver() {
        val pages = LoadedPages(limit = 2)
        for (start in 0..4 step 2) pages.put(start, page(start + 1..start + 2, 6), fresh = false)
        pages.putIds(0, listOf(90, 1), total = 7, fresh = true)
        pages.putIds(2, listOf(2, 3), total = 7, fresh = true) // 4 is pushed to the third page
        pages.putIds(0, listOf(91, 90), total = 8, fresh = true) // one more: the second page is to be asked for again
        assertEquals(listOf(91, 90, 1, 2, 3, 4, 5, 6), pages.ids())
    }

    @Test
    fun aPushedItemThatTheNextPageDoesNotHoldIsGoneForGood() {
        val pages = LoadedPages(limit = 2)
        pages.put(0, page(1..2, 4), fresh = false)
        pages.put(2, page(3..4, 4), fresh = false)
        pages.putIds(0, listOf(90, 1), total = 5, fresh = true)
        pages.putIds(2, listOf(3, 4), total = 5, fresh = true) // 2 was removed
        assertEquals(listOf(90, 1, 3, 4), pages.ids())
        pages.expire()
        assertEquals(listOf(90, 1, 3, 4), pages.ids())
    }
}

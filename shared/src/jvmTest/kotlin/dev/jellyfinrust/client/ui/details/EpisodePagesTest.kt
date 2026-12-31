package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.data.LoadedPages
import dev.jellyfinrust.client.testing.episode
import kotlin.test.Test
import kotlin.test.assertEquals

class EpisodePagesTest {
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
}

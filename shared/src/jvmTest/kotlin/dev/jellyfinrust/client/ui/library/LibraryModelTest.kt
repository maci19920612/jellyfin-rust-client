package dev.jellyfinrust.client.ui.library

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.data.PageSource
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryModelTest {
    private val all = (0 until 120).map { movie("m$it") }
    private val starts = mutableListOf<Int>()

    private fun TestScope.model(source: PageSource) = LibraryModel(source, "l1", "movies", StandardTestDispatcher(testScheduler))

    private val fake = PageSource { _, _, start, limit ->
        starts += start
        ItemsResult(all.drop(start).take(limit), all.size, start)
    }

    @Test
    fun firstPageLoads() = runTest {
        val m = model(fake)
        runCurrent()
        assertEquals(50, m.state.value.items.size)
        assertEquals(120, m.state.value.total)
        assertEquals(listOf(0), starts)
    }

    @Test
    fun nearEndLoadsNextPages() = runTest {
        val m = model(fake)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 10)
        runCurrent()
        assertEquals(listOf(0), starts) // far from the end
        m.loadMoreIfNeeded(lastVisibleIndex = 36)
        runCurrent()
        m.loadMoreIfNeeded(lastVisibleIndex = 90)
        runCurrent()
        assertEquals(listOf(0, 50, 100), starts)
        assertEquals(120, m.state.value.items.size)
    }

    @Test
    fun noDuplicateRequestsWhileLoading() = runTest {
        val gate = CompletableDeferred<Unit>()
        var first = true
        val m = model { l, c, start, limit -> if (!first) gate.await(); first = false; fake.page(l, c, start, limit) }
        runCurrent()
        m.loadMoreIfNeeded(49)
        m.loadMoreIfNeeded(49)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 50), starts)
    }

    @Test
    fun stopsAtTotal() = runTest {
        val m = model(fake)
        runCurrent()
        repeat(5) { m.loadMoreIfNeeded(m.state.value.items.lastIndex); runCurrent() }
        assertEquals(listOf(0, 50, 100), starts)
    }

    @Test
    fun errorKeepsItemsAndRetries() = runTest {
        var fail = false
        val m = model { l, c, start, limit -> if (fail) throw ApiException.Network(IOException("x")) else fake.page(l, c, start, limit) }
        runCurrent()
        fail = true
        m.loadMoreIfNeeded(49)
        runCurrent()
        assertEquals(50, m.state.value.items.size)
        assertEquals("Can't reach the server", m.state.value.error)
        fail = false
        m.retry()
        runCurrent()
        assertEquals(100, m.state.value.items.size)
        assertNull(m.state.value.error)
    }
}

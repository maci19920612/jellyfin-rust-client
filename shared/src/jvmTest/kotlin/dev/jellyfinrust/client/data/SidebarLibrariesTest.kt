package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.testing.library
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SidebarLibrariesTest {
    private val token = MutableStateFlow<String?>(null)
    private val online = MutableStateFlow(false)
    private var fail = false
    private var calls = 0
    private val movies = listOf(library("l1", "Movies", "movies"))

    private fun TestScope.sidebar() = SidebarLibraries(
        source = { calls++; if (fail) throw ApiException.Network(IOException("x")) else movies },
        token = token,
        online = online,
    ).also { it.start(backgroundScope) }

    private fun SidebarLibraries.names() = libraries.value.map(BaseItemDto::name)

    @Test
    fun loadsOnSignInAndClearsOnSignOut() = runTest {
        val s = sidebar()
        runCurrent()
        assertEquals(0, calls)
        token.value = "t1"
        runCurrent()
        assertEquals(listOf("Movies"), s.names())
        token.value = null
        runCurrent()
        assertEquals(emptyList(), s.names())
    }

    @Test
    fun failedLoadIsRetriedWhenTheServerComesBack() = runTest {
        fail = true
        val s = sidebar()
        token.value = "t1"
        runCurrent()
        assertEquals(emptyList(), s.names())
        fail = false
        online.value = true
        runCurrent()
        assertEquals(listOf("Movies"), s.names())
    }

    @Test
    fun failedLoadIsRetriedOnRequest() = runTest {
        fail = true
        online.value = true
        val s = sidebar()
        token.value = "t1"
        runCurrent()
        fail = false
        s.retry()
        runCurrent()
        assertEquals(listOf("Movies"), s.names())
    }

    @Test
    fun retryAskedForDuringSignInIsKept() = runTest {
        var failures = 1
        val s = SidebarLibraries(
            source = { calls++; if (failures-- > 0) throw ApiException.Network(IOException("x")) else movies },
            token = token,
            online = online,
        ).also { it.start(backgroundScope) }
        s.retry() // Home's Retry, before the new session's load has started
        token.value = "t1"
        runCurrent()
        assertEquals(listOf("Movies"), s.names())
    }

    @Test
    fun serverErrorWhileOnlineIsRetriedLater() = runTest {
        var failures = 2
        online.value = true
        val s = SidebarLibraries(
            source = { calls++; if (failures-- > 0) throw ApiException.Http(500) else movies },
            token = token,
            online = online,
        ).also { it.start(backgroundScope) }
        token.value = "t1"
        runCurrent()
        assertEquals(emptyList(), s.names())
        advanceTimeBy(5_001)
        assertEquals(emptyList(), s.names()) // second try failed too: the wait doubles
        advanceTimeBy(10_001)
        assertEquals(listOf("Movies"), s.names())
        assertEquals(3, calls)
    }

    @Test
    fun retryRefreshesALoadedList() = runTest {
        var list = movies
        val s = SidebarLibraries(source = { calls++; list }, token = token, online = online).also { it.start(backgroundScope) }
        token.value = "t1"
        runCurrent()
        list = movies + library("l2", "Documentaries", "movies") // added on the server
        s.retry()
        runCurrent()
        assertEquals(listOf("Movies", "Documentaries"), s.names())
    }

    @Test
    fun comingBackOnlineRefreshes() = runTest {
        var list = movies
        val s = SidebarLibraries(source = { calls++; list }, token = token, online = online).also { it.start(backgroundScope) }
        token.value = "t1"
        runCurrent()
        list = emptyList() // removed on the server while we were offline
        online.value = true
        runCurrent()
        assertEquals(emptyList(), s.names())
    }

    @Test
    fun failedRefreshKeepsTheList() = runTest {
        val s = sidebar()
        token.value = "t1"
        runCurrent()
        fail = true
        s.retry()
        runCurrent()
        advanceTimeBy(600_000)
        assertEquals(listOf("Movies"), s.names())
        assertEquals(2, calls) // no growing-wait retries while a list is shown
    }
}

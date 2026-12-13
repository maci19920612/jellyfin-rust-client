package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.HomeSource
import dev.jellyfinrust.client.data.LatestRow
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.components.Loadable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class HomeModelTest {
    @Test
    fun loadingThenReady() = runTest {
        val data = HomeData(listOf(movie("m1")), emptyList())
        val model = HomeModel(HomeSource { data }, StandardTestDispatcher(testScheduler))
        assertIs<Loadable.Loading>(model.state.value)
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }

    @Test
    fun reloadAlsoRetriesTheSidebar() = runTest {
        var retries = 0
        val model = HomeModel(HomeSource { HomeData(emptyList(), emptyList()) }, StandardTestDispatcher(testScheduler)) { retries++ }
        runCurrent()
        model.reload()
        assertEquals(1, retries)
    }

    @Test
    fun failureThenRetry() = runTest {
        var fail = true
        val data = HomeData(emptyList(), emptyList())
        val model = HomeModel(HomeSource { if (fail) throw ApiException.Network(IOException("x")) else data }, StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(Loadable.Failed("Can't reach the server"), model.state.value)
        fail = false
        model.reload()
        runCurrent()
        assertEquals(Loadable.Ready(data), model.state.value)
    }
}

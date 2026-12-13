package dev.jellyfinrust.client.api

import dev.jellyfinrust.client.data.Connectivity
import dev.jellyfinrust.client.data.LibraryRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs against a real server, only with -Pjfr.liveServer=<url> (admin/admin, seeded by scripts/seed-server.sh). */
class LiveServerTest {
    private val base: String? = System.getProperty("jfr.liveServer")

    @Test
    fun signInListViewsAndItems() = runTest {
        assumeTrue("set -Pjfr.liveServer to run", base != null)
        val http = createHttpClient(platformEngine)
        var creds: Credentials? = null
        val api = JellyfinApi(http, ClientInfo("live-test", "live-test")) { creds }

        assertTrue(api.publicInfo(base!!).id.isNotEmpty())
        val auth = api.authenticate(base, "admin", "admin").result
        creds = Credentials(base, auth.user.id, auth.accessToken)

        val views = api.userViews()
        assertEquals(setOf("Movies", "Shows"), views.map { it.name }.toSet())
        val movies = views.first { it.name == "Movies" }
        val page = api.items(movies.id, listOf("Movie"), 0, 50, Fields.GRID)
        assertEquals(2, page.totalRecordCount)
        val testMovie = api.item(page.items.first { it.name == "Test Movie" }.id)
        assertTrue(testMovie.mediaSources!!.first().size!! > 0)
        println("LIVE: views=${views.map { it.name }} movies=${page.items.map { it.name }} " +
            "streams=${testMovie.mediaSources.first().mediaStreams.map { "${it.type}:${it.codec}:ext=${it.isExternal}" }}")
        api.logout()
    }

    @Test
    fun itemsByIdsGetsJustThoseItems() = runTest {
        assumeTrue("set -Pjfr.liveServer to run", base != null)
        var creds: Credentials? = null
        val api = JellyfinApi(createHttpClient(platformEngine), ClientInfo("live-test", "live-test")) { creds }
        val auth = api.authenticate(base!!, "admin", "admin").result
        creds = Credentials(base, auth.user.id, auth.accessToken)
        val movies = api.userViews().first { it.name == "Movies" }
        val testMovie = api.items(movies.id, listOf("Movie"), 0, 50, Fields.GRID).items.first { it.name == "Test Movie" }

        // Whether or not the server honours Ids, Limit keeps the answer to that many items.
        assertTrue(api.itemsByIds(listOf(testMovie.id), Fields.GRID).items.size <= 1)
        val connectivity = Connectivity(backgroundScope, probe = { true })
        assertEquals(listOf(testMovie.id), LibraryRepository(api, connectivity).itemsByIds(listOf(testMovie.id)).map { it.id })
        api.logout()
    }
}

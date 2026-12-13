package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.inMemoryDb
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What the library repository keeps on the device, and shows when the server can't be reached. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryCacheTest {
    private val server = MockServer()
    private val db = inMemoryDb()

    private suspend fun TestScope.repo(): LibraryRepository {
        lateinit var sessions: SessionRepository
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "d"), onUnauthorized = { sessions.onUnauthorized(it.token) }) {
            sessions.session.value?.credentials()
        }
        sessions = SessionRepository(db.sessionDao(), api)
        server.publicInfo(); server.auth()
        sessions.signIn("http://h", "admin", "admin")
        val connectivity = Connectivity(backgroundScope, probe = { true })
        connectivity.start()
        runCurrent()
        val cache = LibraryCache(db.cachedResponseDao(), owner = { sessions.session.value?.let { it.serverId to it.userId } })
        return LibraryRepository(api, connectivity, cache)
    }

    private fun items(list: List<BaseItemDto>) = ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(list, list.size))
    private fun array(list: List<BaseItemDto>) = ApiJson.encodeToString(ListSerializer(BaseItemDto.serializer()), list)

    private fun serverGoesDown() {
        for (path in listOf("/UserViews", "/Users/u1/Items", "/Users/u1/Items/Resume", "/Users/u1/Items/Latest", "/Shows/NextUp", "/Shows/s1/Seasons", "/Shows/s1/Episodes")) {
            server.on(path) { throw IOException("down") }
        }
        server.on("/Users/u1/Items/s1") { throw IOException("down") }
        server.on("/Items/s1") { throw IOException("down") }
    }

    @Test
    fun aLibraryPageSeenOnlineIsShownOffline() = runTest {
        val repo = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items", items(listOf(movie("m1"), movie("m2"))))
        repo.libraries()
        repo.page("l1", "movies", 0, 50)

        serverGoesDown()
        assertEquals(listOf("Movies"), repo.libraries().map { it.name })
        assertEquals(listOf("m1", "m2"), repo.page("l1", "movies", 0, 50).items.map { it.id })
    }

    @Test
    fun offlineWithNothingSavedStillFails() = runTest {
        val repo = repo()
        serverGoesDown()
        assertFailsWith<ApiException.Network> { repo.page("l1", "movies", 0, 50) }
    }

    @Test
    fun aSeriesListedOnlineOpensOfflineWithItsSeasonsAndEpisodes() = runTest {
        val repo = repo()
        server.json("/Users/u1/Items", items(listOf(series("s1"))))
        server.json("/Shows/s1/Seasons", items(listOf(BaseItemDto(id = "season-1", name = "Season 1", type = "Season"))))
        server.json("/Shows/s1/Episodes", items(listOf(episode("e1"), episode("e2", number = 2))))
        repo.page("l2", "tvshows", 0, 50)
        repo.seasons("s1")
        repo.episodePage("s1", "season-1", 0, 100)

        serverGoesDown()
        assertEquals("Series s1", repo.item("s1").name) // from the library page: the series itself was never opened
        assertEquals(listOf("season-1"), repo.seasons("s1").map { it.id })
        assertEquals(listOf("e1", "e2"), repo.episodePage("s1", "season-1", 0, 100).items.map { it.id })
    }

    @Test
    fun homeSeenOnlineIsShownOffline() = runTest {
        val repo = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"))))
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m2"))))
        server.json("/Shows/NextUp", items(listOf(episode("e1"))))
        repo.home()

        serverGoesDown()
        val home = repo.home()
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(listOf("m2"), home.latest.single().items.map { it.id })
        assertEquals(listOf("e1"), home.nextUp.map { it.id })
    }

    @Test
    fun oneUsersSavedLibraryIsNotShownToAnother() = runTest {
        val repo = repo()
        server.json("/Users/u1/Items", items(listOf(movie("m1"))))
        repo.page("l1", "movies", 0, 50)
        val other = LibraryCache(db.cachedResponseDao(), owner = { "srv1" to "someone-else" })
        assertEquals(null, other.read("page:l1:movies:0:50", ItemsResult.serializer()))
    }
}

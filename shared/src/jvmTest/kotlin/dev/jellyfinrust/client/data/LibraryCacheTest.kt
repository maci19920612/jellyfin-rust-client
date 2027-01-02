package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.details.SeriesDetailsModel
import dev.jellyfinrust.client.ui.home.HomeModel
import dev.jellyfinrust.client.ui.library.LibraryModel
import kotlinx.coroutines.test.StandardTestDispatcher
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** What the library repository keeps on the device, and shows when the server can't be reached. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryCacheTest {
    private val server = MockServer()
    private val db = inMemoryDb()

    private lateinit var connectivity: Connectivity
    private var up = true
    private var now = 0L

    private suspend fun TestScope.repo(watchServer: Boolean = true): LibraryRepository {
        lateinit var sessions: SessionRepository
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "d"), onUnauthorized = { sessions.onUnauthorized(it.token) }) {
            sessions.session.value?.credentials()
        }
        sessions = SessionRepository(db.sessionDao(), api)
        server.publicInfo(); server.auth()
        sessions.signIn("http://h", "admin", "admin")
        connectivity = Connectivity(backgroundScope, probe = { up })
        if (watchServer) connectivity.start()
        runCurrent()
        val cache = LibraryCache(db.cachedResponseDao(), owner = { sessions.session.value?.let { it.serverId to it.userId } }, clock = { ++now })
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
    fun aSavedPageIsReadWithoutAskingTheServer() = runTest {
        val repo = repo()
        assertNull(repo.savedPage("l1", "movies", 0, 50)) // never seen
        server.json("/Users/u1/Items", items(listOf(movie("m1"))))
        repo.page("l1", "movies", 0, 50)
        val asked = server.requests.size
        assertEquals(listOf("m1"), repo.savedPage("l1", "movies", 0, 50)?.items?.map { it.id })
        assertNull(repo.savedPage("l1", "movies", 50, 50))
        assertEquals(asked, server.requests.size)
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
        val home = repo.saved.home()!!
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(listOf("m2"), home.latest.single().items.map { it.id })
        assertEquals(listOf("e1"), home.nextUp.map { it.id })
        assertFailsWith<ApiException.Network> { repo.home() } // the screen is to know that it shows the saved copy
    }

    @Test
    fun nothingIsSavedBeforeTheServerAnswered() = runTest {
        val repo = repo()
        assertNull(repo.saved.home())
        assertNull(repo.saved.item("m1"))
        assertNull(repo.saved.seasons("s1"))
        assertNull(repo.saved.episodePage("s1", null, 0, 100))
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        repo.libraries() // as the sidebar does: libraries alone are no home to show
        assertNull(repo.saved.home())
    }

    @Test
    fun theHomeOfAServerThatFailsForOneRowKeepsThatRowsSavedCopy() = runTest {
        val repo = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"))))
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m2"))))
        server.json("/Shows/NextUp", items(listOf(episode("e1"))))
        repo.home()

        server.on("/Users/u1/Items/Resume") { respond("", HttpStatusCode.InternalServerError) }
        server.json("/Shows/NextUp", items(listOf(episode("e2"))))
        val home = repo.home()
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(listOf("e2"), home.nextUp.map { it.id })
    }

    @Test
    fun aHomeWhoseEveryRowFailedIsNotPassedOffAsTheServersAnswer() = runTest {
        val repo = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"))))
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m2"))))
        server.json("/Shows/NextUp", items(emptyList()))
        repo.home()
        // A proxy answering for a server that is down.
        for (path in listOf("/UserViews", "/Users/u1/Items/Resume", "/Users/u1/Items/Latest", "/Shows/NextUp")) {
            server.on(path) { respond("", HttpStatusCode.BadGateway) }
        }
        assertFailsWith<ApiException.Http> { repo.home() }
    }

    private fun detail(overview: String, positionTicks: Long) =
        ApiJson.encodeToString(BaseItemDto.serializer(), movie("m1", positionTicks = positionTicks).copy(overview = overview))

    @Test
    fun anOpenedItemKeepsItsDetailsWhenAListBringsItWithoutThem() = runTest {
        val repo = repo()
        server.json("/Users/u1/Items/m1", detail("A test.", positionTicks = 1))
        repo.fromServer.item("m1")
        server.json("/Users/u1/Items", items(listOf(movie("m1", positionTicks = 2))))
        repo.page("l1", "movies", 0, 50)
        val saved = repo.saved.item("m1")!!
        assertEquals("A test.", saved.overview)
        assertEquals(2, saved.userData?.playbackPositionTicks) // the list was asked for later

        server.json("/Users/u1/Items/m1", detail("Another test.", positionTicks = 3))
        repo.fromServer.item("m1")
        assertEquals("Another test.", repo.saved.item("m1")!!.overview)
        assertEquals(3, repo.saved.item("m1")!!.userData?.playbackPositionTicks)
    }

    @Test
    fun fromServerFailsWhereTheSavedCopyWouldStandIn() = runTest {
        val repo = repo()
        server.json("/Shows/s1/Seasons", items(listOf(BaseItemDto(id = "season-1", name = "Season 1", type = "Season"))))
        repo.fromServer.seasons("s1")
        serverGoesDown()
        assertEquals(listOf("season-1"), repo.seasons("s1").map { it.id })
        assertFailsWith<ApiException.Network> { repo.fromServer.seasons("s1") }
        assertEquals(listOf("season-1"), repo.saved.seasons("s1")!!.map { it.id })
    }

    @Test
    fun aLibraryPageFromTheServerIsNeverTheSavedOne() = runTest {
        val repo = repo()
        server.json("/Users/u1/Items", items(listOf(movie("m1"))))
        repo.page("l1", "movies", 0, 50)
        serverGoesDown()
        assertEquals(listOf("m1"), repo.page("l1", "movies", 0, 50).items.map { it.id })
        assertFailsWith<ApiException.Network> { repo.pageFromServer.page("l1", "movies", 0, 50) }
        // It answers again, but is still thought to be offline: it is asked all the same, and its answer kept.
        up = false
        connectivity.check()
        server.json("/Users/u1/Items", items(listOf(movie("m2"))))
        assertEquals(listOf("m2"), repo.pageFromServer.page("l1", "movies", 0, 50).items.map { it.id })
        serverGoesDown()
        assertEquals(listOf("m2"), repo.page("l1", "movies", 0, 50).items.map { it.id })
    }

    @Test
    fun aServerKnownToBeOfflineIsAskedOnlyForWhatIsNotSaved() = runTest {
        val repo = repo()
        server.json("/Shows/s1/Seasons", items(listOf(BaseItemDto(id = "season-1", name = "Season 1", type = "Season"))))
        repo.fromServer.seasons("s1")
        up = false
        connectivity.check()
        val before = server.requests.size
        assertFailsWith<ApiException.Network> { repo.fromServer.seasons("s1") }
        assertEquals(before, server.requests.size)
        server.json("/Shows/s2/Seasons", items(emptyList()))
        assertEquals(emptyList(), repo.fromServer.seasons("s2"))
        assertEquals(before + 1, server.requests.size)
    }

    @Test
    fun oneUsersSavedLibraryIsNotShownToAnother() = runTest {
        val repo = repo()
        server.json("/Users/u1/Items", items(listOf(movie("m1"))))
        repo.page("l1", "movies", 0, 50)
        val other = LibraryCache(db.cachedResponseDao(), owner = { "srv1" to "someone-else" })
        assertEquals(null, other.read("page:l1:movies:0:50", ItemsResult.serializer()))
    }

    @Test
    fun aWatchedEpisodeFetchedOnItsOwnIsWatchedInTheSavedPageToo() = runTest {
        val repo = repo()
        val listed = listOf(episode("e1").copy(overview = "A test."), episode("e2", number = 2))
        server.json("/Shows/s1/Episodes", items(listed))
        repo.fromServer.episodePage("s1", "season-1", 0, 100)
        assertEquals(listOf(0L, 0L), repo.saved.episodePage("s1", "season-1", 0, 100)!!.items.map { it.userData?.playbackPositionTicks })

        server.json("/Users/u1/Items", items(listOf(episode("e1", positionTicks = 7))))
        repo.itemsByIds(listOf("e1"))
        val saved = repo.saved.episodePage("s1", "season-1", 0, 100)!!.items
        assertEquals(listOf(7L, 0L), saved.map { it.userData?.playbackPositionTicks })
        assertEquals("A test.", saved[0].overview)
        assertEquals("A test.", repo.saved.item("e1")!!.overview)
    }

    @Test
    fun aWatchedMovieFetchedOnItsOwnIsWatchedInTheSavedLibraryPageToo() = runTest {
        val repo = repo()
        server.json("/Users/u1/Items", items(listOf(movie("m1"), movie("m2"))))
        repo.page("l1", "movies", 0, 50)
        now++ // watched later
        server.json("/Users/u1/Items", items(listOf(movie("m1", positionTicks = 7))))
        repo.itemsByIds(listOf("m1"))
        val saved = repo.savedPage("l1", "movies", 0, 50)!!.items
        assertEquals(listOf(7L, 0L), saved.map { it.userData?.playbackPositionTicks ?: 0L })
    }

    @Test
    fun aRefreshDoesNotWaitForALibrariesCallThatHungBeforeTheCheck() = runTest {
        val repo = repo()
        var hangs = true
        server.on("/UserViews") {
            if (hangs) awaitCancellation()
            respond(items(listOf(library("l1", "Movies", "movies"))), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
        }
        val hung = launch { repo.libraries() }
        waitForReal { server.requests.any { it.url.encodedPath == "/UserViews" } }
        hangs = false
        assertEquals(true, repo.checkServer())
        assertEquals(listOf("Movies"), repo.libraries().map { it.name })
        hung.cancel()
    }

    /** The mock engine answers on real threads. */
    private suspend fun TestScope.waitForReal(condition: () -> Boolean) {
        repeat(300) {
            runCurrent()
            if (condition()) return
            withContext(Dispatchers.Default) { delay(10) }
        }
        error("timed out")
    }

    @Test
    fun retryReachesAServerThatIsBackAlthoughItIsStillThoughtOffline() = runTest {
        val repo = repo(watchServer = false) // no probe of its own finds the server back first
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        for (path in listOf("/Users/u1/Items/Resume", "/Shows/NextUp")) server.json(path, items(emptyList()))
        server.json("/Users/u1/Items/Latest", array(emptyList()))
        server.json("/Users/u1/Items", items(listOf(series("s1"))))
        repo.home() // kept, but nothing to show
        repo.page("l2", "tvshows", 0, 50) // the series is kept, its seasons aren't
        up = false
        connectivity.check()

        val home = HomeModel(repo, dispatcher, saved = repo.saved, checkServer = repo::checkServer)
        val show = SeriesDetailsModel(repo.fromServer, "s1", dispatcher, saved = repo.saved, checkServer = repo::checkServer)
        waitForReal { home.state.value is Loadable.Failed }
        waitForReal { (show.state.value as? Loadable.Ready)?.value?.episodes is Loadable.Failed }

        up = true
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m1"))))
        server.json("/Users/u1/Items/s1", ApiJson.encodeToString(BaseItemDto.serializer(), series("s1")))
        server.json("/Shows/s1/Seasons", items(emptyList()))
        server.json("/Shows/s1/Episodes", items(listOf(episode("e1"))))
        show.retryEpisodes()
        waitForReal { (show.state.value as? Loadable.Ready)?.value?.episodes is Loadable.Ready }
        up = false
        connectivity.check() // thought offline again
        up = true
        home.reload()
        waitForReal { home.state.value is Loadable.Ready }
    }

    @Test
    fun aHomeAskedForInPartWhileThoughtOfflineIsNotTheServersAnswer() = runTest {
        val repo = repo(watchServer = false)
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"))))
        server.json("/Shows/NextUp", items(listOf(episode("e1"))))
        server.on("/Users/u1/Items/Latest") { respond("", HttpStatusCode.NotFound) } // never kept
        repo.home()
        up = false
        connectivity.check()
        // The server is back, and only the row that isn't kept is asked for.
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m2"))))
        assertFailsWith<ApiException.Network> { repo.home() }
        assertEquals(ConnectionState.Online, connectivity.state.value) // so a second load asks for all of it
        assertEquals(listOf("m2"), repo.home().latest.single().items.map { it.id })
    }

    @Test
    fun savedLibraryPageShowsWhileServerHangs() = runTest {
        val repo = repo(watchServer = false)
        server.json("/Users/u1/Items", items(listOf(movie("m1"), movie("m2"))))
        repo.page("l1", "movies", 0, 50)
        // The server accepts the connection and never answers.
        server.on("/Users/u1/Items") { awaitCancellation() }
        val model = LibraryModel(
            repo.freshPage, "l1", "movies", StandardTestDispatcher(testScheduler),
            fromServer = repo.pageFromServer, saved = repo, checkServer = repo::checkServer,
        )
        try {
            waitForReal { model.state.value.items.map { it.id } == listOf("m1", "m2") }
        } finally {
            model.dispose()
        }
    }

    @Test
    fun freshPageSkipsServerKnownToBeOfflineWhenSaved() = runTest {
        val repo = repo(watchServer = false)
        server.json("/Users/u1/Items", items(listOf(movie("m1"))))
        repo.page("l1", "movies", 0, 50)
        up = false
        connectivity.check()
        val before = server.requests.size
        assertFailsWith<ApiException.Network> { repo.freshPage.page("l1", "movies", 0, 50) }
        assertEquals(before, server.requests.size)
        server.json("/Users/u1/Items", items(emptyList()))
        assertEquals(emptyList(), repo.freshPage.page("l2", "movies", 0, 50).items)
        assertEquals(before + 1, server.requests.size)
    }
}

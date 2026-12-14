package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.inMemoryDb
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRepositoryTest {
    private val server = MockServer()
    private val db = inMemoryDb()
    private var probes = 0

    private suspend fun TestScope.repo(sessionKey: () -> String? = { null }): Pair<LibraryRepository, SessionRepository> {
        lateinit var sessions: SessionRepository
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "d"), onUnauthorized = { sessions.onUnauthorized(it.token) }) {
            sessions.session.value?.credentials()
        }
        sessions = SessionRepository(db.sessionDao(), api)
        server.publicInfo(); server.auth()
        sessions.signIn("http://h", "admin", "admin")
        val connectivity = Connectivity(backgroundScope, probe = { probes++; true })
        connectivity.start()
        runCurrent()
        return LibraryRepository(api, connectivity, sessionKey = sessionKey) to sessions
    }

    private fun items(list: List<BaseItemDto>) = ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(list, list.size))
    private fun array(list: List<BaseItemDto>) = ApiJson.encodeToString(ListSerializer(BaseItemDto.serializer()), list)

    @Test
    fun episodeCountCountsOnlyEpisodesThatCanBeDownloaded() = runTest {
        val (repo) = repo()
        server.json(
            "/Shows/s1/Episodes",
            """{"Items":[{"Id":"e1","LocationType":"FileSystem","MediaSources":[{"Id":"e1"}]},{"Id":"e2","MediaSources":[{"Id":"e2"}]},""" +
                """{"Id":"e3","LocationType":"Virtual","MediaSources":[{"Id":"e3"}]},{"Id":"e4","LocationType":"FileSystem"}],"TotalRecordCount":4}""",
        )
        assertEquals(2, repo.episodeCount("s1"))
        assertEquals(setOf("e1", "e2"), repo.seasonEpisodeIds("s1", "season-1"))
    }

    @Test
    fun librariesAskedAtOnceAreFetchedOnce() = runTest {
        val (repo) = repo()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        server.on("/UserViews") {
            gate.await()
            respond(items(listOf(library("l1", "Movies", "movies"))), HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"))
        }
        val calls = List(3) { this.async { repo.libraries() } }
        runCurrent()
        gate.complete(Unit)
        assertEquals(List(3) { listOf("Movies") }, calls.map { c -> c.await().map { it.name } })
        assertEquals(1, server.requests.count { it.url.encodedPath == "/UserViews" }, "the home, the sidebar and the sync share one request")
        repo.libraries()
        assertEquals(2, server.requests.count { it.url.encodedPath == "/UserViews" }, "a later call asks again")
    }

    @Test
    fun aFailedSharedLibrariesCallFailsEveryoneWaitingAndTheNextCallAsksAgain() = runTest {
        val (repo) = repo()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var failing = true
        server.on("/UserViews") {
            gate.await()
            if (failing) respond("", HttpStatusCode.NotFound)
            else respond(items(listOf(library("l1", "Movies", "movies"))), HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"))
        }
        val leader = this.async { runCatching { repo.libraries() } }
        runCurrent()
        val follower = this.async { runCatching { repo.libraries() } }
        runCurrent()
        gate.complete(Unit)
        // The mock engine answers on a real thread: wait in real time, and fail rather than hang.
        val done = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeoutOrNull(3_000) { leader.join(); follower.join() }
        }
        assertEquals(true, done != null, "neither hangs")
        val errors = listOf(leader.await(), follower.await()).map { it.exceptionOrNull() }
        assertEquals(true, errors.all { it is ApiException.NotFound }, "both fail with the server's error: $errors")
        assertEquals(1, server.requests.count { it.url.encodedPath == "/UserViews" })
        failing = false
        assertEquals(listOf("Movies"), repo.libraries().map { it.name })
        assertEquals(2, server.requests.count { it.url.encodedPath == "/UserViews" })
    }

    @Test
    fun librariesAskedUnderAnotherSessionAreNotShared() = runTest {
        var token = "a"
        val (keyed) = repo { token }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        server.on("/UserViews") {
            gate.await()
            respond(items(listOf(library("l1", "Movies", "movies"))), HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"))
        }
        val first = this.async { keyed.libraries() }
        runCurrent()
        token = "b"
        val second = this.async { keyed.libraries() }
        runCurrent()
        gate.complete(Unit)
        first.await(); second.await()
        assertEquals(2, server.requests.count { it.url.encodedPath == "/UserViews" })
    }

    @Test
    fun aCancelledLibrariesCallDoesNotFailTheOthersWaitingOnIt() = runTest {
        val (repo) = repo()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        server.on("/UserViews") {
            gate.await()
            respond(items(listOf(library("l1", "Movies", "movies"))), HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"))
        }
        val first = this.async { repo.libraries() }
        runCurrent()
        val second = this.async { repo.libraries() }
        runCurrent()
        first.cancel()
        runCurrent()
        gate.complete(Unit)
        assertEquals(listOf("Movies"), second.await().map { it.name })
    }

    @Test
    fun librariesFiltersCollectionTypes() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"), library("l2", "Music", "music"), library("l3", "Shows", "tvshows"))))
        assertEquals(listOf("Movies", "Shows"), repo.libraries().map { it.name })
    }

    @Test
    fun homeDropsEmptyRows() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"), library("l3", "Shows", "tvshows"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"))))
        server.on("/Users/u1/Items/Latest") { request ->
            val body = if (request.url.parameters["ParentId"] == "l1") array(listOf(movie("m2"))) else array(emptyList())
            respond(body, HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json"))
        }
        server.json("/Users/u1/Items", items(emptyList())) // the shows library has no series
        val home = repo.home()
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(listOf("Movies"), home.latest.map { it.library.name })
    }

    @Test
    fun aShowsLibraryListsItsNewestSeriesNotEpisodes() = runTest {
        // Latest on rust-impl answers episodes, newest first, so a show row repeated one series' poster.
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l3", "Shows", "tvshows"))))
        server.json("/Users/u1/Items/Resume", items(emptyList()))
        server.json("/Users/u1/Items/Latest", array(listOf(episode("e1"), episode("e2"))))
        server.json("/Users/u1/Items", items(listOf(series("s1"), series("s2"))))
        val home = repo.home()
        assertEquals(listOf("s1", "s2"), home.latest.single().items.map { it.id })
        val request = server.requests.single { it.url.encodedPath == "/Users/u1/Items" }.url.parameters
        assertEquals("Series", request["IncludeItemTypes"])
        assertEquals("DateCreated", request["SortBy"])
        assertEquals("Descending", request["SortOrder"])
        assertEquals("l3", request["ParentId"])
    }

    @Test
    fun homeHasTheLibrariesAndNextUpAsTheWebHomeDoes() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"), library("l3", "Shows", "tvshows"))))
        server.json("/Users/u1/Items/Resume", items(emptyList()))
        server.json("/Users/u1/Items/Latest", array(emptyList()))
        server.json("/Users/u1/Items", items(emptyList()))
        server.json("/Shows/NextUp", items(listOf(episode("e2"))))
        val home = repo.home()
        assertEquals(listOf("Movies", "Shows"), home.libraries.map { it.name })
        assertEquals(listOf("e2"), home.nextUp.map { it.id })
        assertEquals("u1", server.requests.single { it.url.encodedPath == "/Shows/NextUp" }.url.parameters["UserId"])
    }

    @Test
    fun oneBrokenLibraryDoesNotHideTheRest() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"), library("l3", "Shows", "tvshows"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"))))
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m2"))))
        server.on("/Users/u1/Items") { respond("", HttpStatusCode.InternalServerError) } // the shows library is broken
        val home = repo.home()
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(listOf("Movies"), home.latest.map { it.library.name })
    }

    @Test
    fun brokenContinueWatchingDoesNotHideTheRows() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.on("/Users/u1/Items/Resume") { respond("", HttpStatusCode.InternalServerError) }
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m2"))))
        val home = repo.home()
        assertEquals(emptyList(), home.resume)
        assertEquals(listOf("Movies"), home.latest.map { it.library.name })
    }

    @Test
    fun episodePagesAskForWhatTheListShowsOnly() = runTest {
        val (repo) = repo()
        server.json("/Shows/s1/Episodes", items(listOf(movie("e1"))))
        repo.episodePage("s1", "season-1", startIndex = 100, limit = 100)
        val request = server.requests.last()
        assertEquals("Overview", request.url.parameters["Fields"])
        assertEquals("100", request.url.parameters["StartIndex"])
        assertEquals("100", request.url.parameters["Limit"])
        assertEquals("season-1", request.url.parameters["seasonId"])
    }

    @Test
    fun brokenLibraryListStillShowsContinueWatching() = runTest {
        val (repo) = repo()
        server.on("/UserViews") { respond("", HttpStatusCode.InternalServerError) }
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"))))
        val home = repo.home()
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(emptyList(), home.latest)
    }

    @Test
    fun everyRowFailingIsAnErrorNotAnEmptyServer() = runTest {
        val (repo) = repo()
        server.on("/UserViews") { respond("", HttpStatusCode.InternalServerError) }
        server.on("/Users/u1/Items/Resume") { respond("", HttpStatusCode.InternalServerError) }
        assertFailsWith<ApiException.Http> { repo.home() }
    }

    @Test
    fun everyLatestRowFailingWithNothingToResumeIsAnError() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items/Resume", items(emptyList()))
        server.on("/Users/u1/Items/Latest") { respond("", HttpStatusCode.InternalServerError) }
        assertFailsWith<ApiException.Http> { repo.home() }
    }

    @Test
    fun repeatedItemsInARowAreShownOnce() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"), movie("m1"))))
        server.json("/Users/u1/Items/Latest", array(listOf(movie("m2"), movie("m2"), movie("m3"))))
        val home = repo.home()
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(listOf("m2", "m3"), home.latest.single().items.map { it.id })
    }

    @Test
    fun itemsTheAppCantOpenAreLeftOut() = runTest {
        val (repo) = repo()
        val boxSet = BaseItemDto(id = "b1", name = "Collection", type = "BoxSet")
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"), library("l2", "Shows", "tvshows"))))
        server.json("/Users/u1/Items/Resume", items(listOf(movie("m1"), boxSet)))
        server.on("/Users/u1/Items/Latest") { request ->
            val body = if (request.url.parameters["ParentId"] == "l1") array(listOf(boxSet, movie("m2"))) else array(listOf(boxSet))
            respond(body, HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json"))
        }
        server.json("/Users/u1/Items", items(listOf(boxSet))) // the shows library lists only something unopenable
        val home = repo.home()
        assertEquals(listOf("m1"), home.resume.map { it.id })
        assertEquals(listOf("Movies"), home.latest.map { it.library.name })
        assertEquals(listOf("m2"), home.latest.single().items.map { it.id })
    }

    @Test
    fun onlyUnopenableItemsWhileTheRestFailedIsAnError() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"))))
        server.json("/Users/u1/Items/Resume", items(listOf(BaseItemDto(id = "b1", name = "Collection", type = "BoxSet"))))
        server.on("/Users/u1/Items/Latest") { respond("", HttpStatusCode.InternalServerError) }
        assertFailsWith<ApiException.Http> { repo.home() }
    }

    @Test
    fun aLibraryListedTwiceIsShownOnce() = runTest {
        val (repo) = repo()
        server.json("/UserViews", items(listOf(library("l1", "Movies", "movies"), library("l1", "Movies", "movies"))))
        assertEquals(listOf("l1"), repo.libraries().map { it.id })
    }

    @Test
    fun pageUsesItemTypePerCollection() = runTest {
        val (repo) = repo()
        server.json("/Users/u1/Items", items(listOf(series("s1"))))
        repo.page("l3", "tvshows", startIndex = 50, limit = LibraryRepository.PAGE_SIZE)
        assertEquals("Series", server.requests.last().url.parameters["IncludeItemTypes"])
        assertEquals("50", server.requests.last().url.parameters["StartIndex"])
        assertEquals("50", server.requests.last().url.parameters["Limit"])
        repo.page("l1", "movies", startIndex = 0, limit = LibraryRepository.PAGE_SIZE)
        assertEquals("Movie", server.requests.last().url.parameters["IncludeItemTypes"])
    }

    @Test
    fun unauthorizedSignsOut() = runTest {
        val (repo, sessions) = repo()
        server.on("/UserViews") { respond("", HttpStatusCode.Unauthorized) }
        assertFailsWith<ApiException.Unauthorized> { repo.libraries() }
        assertNull(sessions.session.value)
    }

    @Test
    fun networkErrorMarksOffline() = runTest {
        val (repo) = repo()
        val before = probes
        server.on("/UserViews") { throw IOException("down") }
        assertFailsWith<ApiException.Network> { repo.libraries() }
        runCurrent()
        assertEquals(before + 1, probes)
    }

    private fun itemRequests(path: String) = server.requests.filter { it.url.encodedPath == path }

    @Test
    fun itemsByIdsFromAServerThatHonoursIdsTakesOneRequest() = runTest {
        val (repo, _) = repo()
        server.on("/Users/u1/Items") { request ->
            val ids = request.url.parameters["Ids"].orEmpty().split(',')
            respond(items(ids.map { movie(it) }), HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json"))
        }
        assertEquals(setOf("m1", "m2"), repo.itemsByIds(listOf("m1", "m2")).map { it.id }.toSet())
        val list = itemRequests("/Users/u1/Items").single()
        assertEquals("m1,m2", list.url.parameters["Ids"])
        assertEquals(emptyList(), server.requests.filter { it.url.encodedPath.startsWith("/Users/u1/Items/") })
    }

    @Test
    fun itemsByIdsCopesWithAServerThatIgnoresIds() = runTest {
        val (repo, _) = repo()
        // Like rust-impl: Ids is dropped, so the request lists whatever comes first, up to Limit.
        server.json("/Users/u1/Items", items(listOf(movie("x1"), movie("m2"), movie("x3"))))
        server.json("/Users/u1/Items/m1", ApiJson.encodeToString(BaseItemDto.serializer(), movie("m1", positionTicks = 7)))
        server.on("/Users/u1/Items/gone") { respond("", HttpStatusCode.NotFound) }
        val result = repo.itemsByIds(listOf("m1", "m2", "gone"))
        assertEquals(listOf("m2", "m1"), result.map { it.id }) // nothing unrelated, the missing one on its own, a deleted one left out
        assertEquals(7L, result.single { it.id == "m1" }.userData?.playbackPositionTicks)
        // A server that ignores Ids can still return at most that many items.
        assertEquals("3", itemRequests("/Users/u1/Items").single().url.parameters["Limit"])
        assertEquals(listOf("/Users/u1/Items/m1", "/Users/u1/Items/gone"), server.requests.map { it.url.encodedPath }.filter { it.startsWith("/Users/u1/Items/") })
    }
}

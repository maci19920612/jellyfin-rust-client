package dev.jellyfinrust.client.data

import kotlinx.coroutines.test.StandardTestDispatcher
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.platform.LocalNetworkAccess
import dev.jellyfinrust.client.platform.LocalNetworkAnswer
import dev.jellyfinrust.client.platform.LocalNetworkPermission
import dev.jellyfinrust.client.platform.NoLocalNetworkAccess
import dev.jellyfinrust.client.platform.ResolvedAddress
import dev.jellyfinrust.client.platform.localNetworkWay
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.SessionDao
import dev.jellyfinrust.client.data.db.SessionEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.inMemoryDb
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SessionRepositoryTest {
    private val db = inMemoryDb()
    private val server = MockServer()
    private lateinit var repo: SessionRepository

    private fun repo(
        server: MockServer = this.server,
        decodeContext: CoroutineContext = Dispatchers.Default,
        localNetworkAccess: LocalNetworkAccess = NoLocalNetworkAccess,
    ): SessionRepository {
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "dev1"), decodeContext = decodeContext) {
            repo.session.value?.credentials()
        }
        repo = SessionRepository(db.sessionDao(), api, localNetworkAccess)
        return repo
    }

    private class FakeLocalNetworkAccess(
        var current: LocalNetworkPermission = LocalNetworkPermission.Granted,
        var promptResult: LocalNetworkPermission = current,
        /** Where the server's name leads; empty when that isn't known. */
        val lookup: List<ResolvedAddress> = emptyList(),
    ) : LocalNetworkAccess {
        var prompts = 0
        override val isRequired = true
        override val statusFlow = kotlinx.coroutines.flow.MutableStateFlow(current)
        override fun status() = current
        var lookups = 0
        override suspend fun wayTo(serverUrl: String) = localNetworkWay(serverUrl, lookup).also { lookups++ }
        override suspend fun ensureAllowed(): LocalNetworkAnswer {
            prompts++
            current = promptResult
            statusFlow.value = promptResult
            return LocalNetworkAnswer(promptResult, asked = true)
        }
    }

    @Test
    fun signInPersistsSession() = runTest {
        server.publicInfo(); server.auth()
        val session = repo().signIn("127.0.0.1:8150/", "admin", "admin")

        assertEquals(Session("http://127.0.0.1:8150", "srv1", "u1", "admin", "tok"), session)
        assertEquals(session, repo.session.value)
        assertEquals("tok", db.sessionDao().get()?.token)
    }

    @Test
    fun wrongPasswordIsInvalidCredentials() = runTest {
        server.publicInfo(); server.auth(HttpStatusCode.Unauthorized)
        assertFailsWith<SignInError.InvalidCredentials> { repo().signIn("http://h", "admin", "nope") }
        assertNull(repo.session.value)
    }

    @Test
    fun aRefusedSignInIsAboutTheAccountNotTheAddress() = runTest {
        // Upstream answers 403 for a disabled account or one without remote access.
        server.publicInfo(); server.auth(HttpStatusCode.Forbidden)
        val error = assertFailsWith<SignInError.Refused> { repo().signIn("http://h", "admin", "admin") }
        assertEquals("This account isn't allowed to sign in. Ask the server's admin.", error.message)
        assertNull(repo.session.value)
    }

    @Test
    fun overloadedOrFailingSignInIsRefusedToo() = runTest {
        // Each says what to do, not only the status.
        val expected = mapOf(
            HttpStatusCode.TooManyRequests to "Too many sign-in attempts. Wait a minute, then try again.",
            HttpStatusCode.InternalServerError to "The server couldn't sign you in (error 500). Try again later.",
            HttpStatusCode.ServiceUnavailable to "The server couldn't sign you in (error 503). Try again later.",
        )
        for ((status, message) in expected) {
            server.publicInfo(); server.auth(status)
            val error = assertFailsWith<SignInError.Refused> { repo().signIn("http://h", "admin", "admin") }
            assertEquals(message, error.message)
        }
    }

    @Test
    fun aMissingSignInEndpointIsAboutTheServer() = runTest {
        // A proxy answering 404 for the sign-in call: the address, not the account, is the problem.
        server.publicInfo(); server.auth(HttpStatusCode.NotFound)
        assertFailsWith<SignInError.Other> { repo().signIn("http://h", "admin", "admin") }
    }

    @Test
    fun unreachableServer() = runTest {
        server.on("/System/Info/Public") { throw IOException("refused") }
        assertFailsWith<SignInError.ServerUnreachable> { repo().signIn("http://h", "admin", "admin") }
    }

    @Test
    fun notAServer() = runTest {
        server.on("/System/Info/Public") {
            respond("<html>router</html>", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html"))
        }
        assertFailsWith<SignInError.NotAServer> { repo().signIn("http://h", "admin", "admin") }
    }

    @Test
    fun aPastedWebUiRouteSuggestsTheServerAboveItWithoutSigningIn() = runTest {
        // The password only goes where the user typed: the server above is offered, not used.
        server.publicInfo(); server.auth()
        val error = assertFailsWith<SignInError.Other> {
            repo().signIn("http://h/web/configurationpage?name=X", "admin", "admin")
        }
        assertEquals("There's no server at http://h/web/configurationpage, but there is one at http://h. Type that address to sign in there.", error.message)
        assertNull(repo.session.value)
        assertTrue(server.requests.none { it.url.encodedPath.endsWith("/Users/AuthenticateByName") })
    }

    @Test
    fun aMissingServerUnderAWebFolderIsNotSwappedForAnotherServerAboveIt() = runTest {
        // Jellyfin A at /web/jellyfin was removed (404); Jellyfin B answers at the root.
        server.publicInfo(); server.auth()
        assertFailsWith<SignInError.Other> { repo().signIn("http://h/web/jellyfin", "admin", "admin") }
        assertNull(repo.session.value)
        assertTrue(server.requests.none { it.url.encodedPath.endsWith("/Users/AuthenticateByName") })
    }

    @Test
    fun aServerUnderAFolderNamedWebKeepsItsPath() = runTest {
        server.json("/web/jellyfin/System/Info/Public", """{"Id":"srv1","ServerName":"Test","Version":"10.11.0"}""")
        server.json("/web/jellyfin/Users/AuthenticateByName", """{"User":{"Id":"u1","Name":"admin"},"AccessToken":"tok","ServerId":"srv1"}""")
        val session = repo().signIn("http://h/web/jellyfin", "admin", "admin")
        assertEquals("http://h/web/jellyfin", session.serverUrl)
    }

    @Test
    fun aServerThatIsDownOrRefusingIsNotSwappedForTheAddressAboveIt() = runTest {
        // A server at /web/jellyfin that a proxy reports down must not send sign-in to whatever answers at the root.
        server.publicInfo(); server.auth()
        for (status in listOf(HttpStatusCode.BadGateway, HttpStatusCode.ServiceUnavailable, HttpStatusCode.Forbidden, HttpStatusCode.TooManyRequests)) {
            server.on("/web/jellyfin/System/Info/Public") { respond("", status) }
            assertFailsWith<SignInError> { repo().signIn("http://h/web/jellyfin", "admin", "admin") }
            assertNull(repo.session.value, "status $status")
        }
        assertTrue(server.requests.none { it.url.encodedPath == "/Users/AuthenticateByName" })
    }

    @Test
    fun noServerAtEitherAddressIsNotAServer() = runTest {
        assertFailsWith<SignInError.NotAServer> { repo().signIn("http://h/web/home", "admin", "admin") }
    }

    @Test
    fun blankServerIsOther() = runTest {
        val e = assertFailsWith<SignInError.Other> { repo().signIn(" ", "admin", "admin") }
        assertEquals("Enter a server address", e.message)
    }

    @Test
    fun signOutClearsSessionKeepsDownloads() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")
        db.downloadDao().upsert(download("i1"))

        repo.signOut()

        assertNull(repo.session.value)
        assertNull(db.sessionDao().get())
        assertNotNull(db.downloadDao().get("srv1", "u1", "i1"))
        assertEquals("/Sessions/Logout", server.requests.last().url.encodedPath)
    }

    @Test
    fun signingOutAnOlderSessionLeavesTheNewOneAlone() = runTest {
        server.publicInfo(); server.auth()
        val old = repo().signIn("http://h", "admin", "admin")
        server.json("/Users/AuthenticateByName", """{"User":{"Id":"u1","Name":"admin"},"AccessToken":"tok2","ServerId":"srv1"}""")
        repo.signIn("http://h", "admin", "admin")

        repo.signOut(old) // clicked while the old session was shown; ran after the new sign-in

        assertEquals("tok2", repo.session.value?.token)
        assertEquals("tok2", db.sessionDao().get()?.token)
        val logout = server.requests.last()
        assertEquals("/Sessions/Logout", logout.url.encodedPath)
        assertTrue(logout.headers[HttpHeaders.Authorization]!!.contains("Token=\"${old.token}\""))
    }

    @Test
    fun signOutClearsBeforeServerAnswers() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")
        val gate = CompletableDeferred<Unit>()
        server.on("/Sessions/Logout") { gate.await(); respond("", HttpStatusCode.NoContent) }

        val job = launch { repo.signOut() }
        runCurrent()
        assertNull(repo.session.value)
        gate.complete(Unit)
        job.join()
    }

    @Test
    fun signOutSurvivesStorageFailure() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")
        val failing = object : SessionDao by db.sessionDao() {
            override suspend fun clear() = throw IllegalStateException("disk full")
        }
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "dev1")) { null }
        val repo2 = SessionRepository(failing, api)
        repo2.load()

        repo2.signOut()

        assertNull(repo2.session.value)
        assertEquals("/Sessions/Logout", server.requests.last().url.encodedPath)
    }

    @Test
    fun signInFollowsRedirectToHttps() = runTest {
        server.on("/System/Info/Public") { request ->
            if (request.url.protocol.name == "http") {
                respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, "https://h/System/Info/Public"))
            } else {
                respond("""{"Id":"srv1"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        server.auth()
        val session = repo().signIn("h", "admin", "admin")

        assertEquals("https://h", session.serverUrl)
        assertEquals("https://h/Users/AuthenticateByName", server.requests.last().url.toString())
    }

    @Test
    fun slowServerStillSignsIn() = runTest {
        // The engine and the decoding on the test's clock: the answer's 6 s and the request's timeout pass in virtual time.
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockServer(dispatcher)
        server.on("/System/Info/Public") {
            kotlinx.coroutines.delay(6_000) // DNS, TLS and a redirect on a weak mobile link
            respond("""{"Id":"srv1"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        server.auth()
        assertEquals("srv1", repo(server, dispatcher).signIn("http://h", "admin", "admin").serverId)
        assertTrue(testScheduler.currentTime >= 6_000, "${testScheduler.currentTime}")
    }

    @Test
    fun missingServerIdFallsBackToPublicInfo() = runTest {
        server.publicInfo()
        server.json("/Users/AuthenticateByName", """{"User":{"Id":"u1","Name":"admin"},"AccessToken":"tok"}""")
        assertEquals("srv1", repo().signIn("http://h", "admin", "admin").serverId)
    }

    @Test
    fun plainHttpRedirectToAnotherAddressAsksToTypeIt() = runTest {
        server.on("/System/Info/Public") { request ->
            if (request.url.host == "192.168.1.5") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://media.example.com/System/Info/Public"))
            } else {
                respond("""{"Id":"srv1"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        server.auth()
        val error = assertFailsWith<SignInError.Other> { repo().signIn("http://192.168.1.5", "admin", "admin") }
        assertEquals("The server moved to http://media.example.com. Type that address to sign in there.", error.message)
        assertTrue(server.requests.none { it.url.encodedPath == "/Users/AuthenticateByName" })

        // Typed directly, the login screen's own warning applies and sign-in goes ahead.
        assertEquals("http://media.example.com", repo().signIn("http://media.example.com", "admin", "admin").serverUrl)
    }

    @Test
    fun httpsRedirectToAnotherHostAsksToTypeIt() = runTest {
        server.on("/System/Info/Public") { request ->
            if (request.url.host == "media.example.com") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://other.example.net/System/Info/Public"))
            } else {
                respond("""{"Id":"srv1"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        server.auth()
        val error = assertFailsWith<SignInError.Other> { repo().signIn("https://media.example.com", "admin", "admin") }
        assertEquals("The server moved to https://other.example.net. Type that address to sign in there.", error.message)
        assertTrue(server.requests.none { it.url.encodedPath == "/Users/AuthenticateByName" })
    }

    @Test
    fun upgradeToHttpsOnTheSameHostIsFollowed() = runTest {
        server.on("/System/Info/Public") { request ->
            if (request.url.protocol.name == "http") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://nas:8920/System/Info/Public"))
            } else {
                respond("""{"Id":"srv1"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        server.auth()
        assertEquals("https://nas:8920", repo().signIn("http://nas:8096", "admin", "admin").serverUrl)
    }

    @Test
    fun samePlaceRedirectToASubPathIsFollowed() = runTest {
        server.on("/System/Info/Public") { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://h/jf/System/Info/Public")) }
        server.json("/jf/System/Info/Public", """{"Id":"srv1"}""")
        server.json("/jf/Users/AuthenticateByName", """{"User":{"Id":"u1","Name":"admin"},"AccessToken":"tok","ServerId":"srv1"}""")
        assertEquals("http://h/jf", repo().signIn("http://h", "admin", "admin").serverUrl)
    }

    @Test
    fun signInIsNotPostedToAnotherAddress() = runTest {
        server.publicInfo()
        server.on("/Users/AuthenticateByName") {
            respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, "http://other/Users/AuthenticateByName"))
        }
        val error = assertFailsWith<SignInError.Other> { repo().signIn("http://h", "admin", "admin") }
        assertEquals("The server sent sign-in to another address. Sign-in stopped.", error.message)
        assertTrue(server.requests.none { it.url.host == "other" })
    }

    @Test
    fun redirectFromHttpsToHttpStopsSignIn() = runTest {
        server.on("/System/Info/Public") { request ->
            if (request.url.protocol.name == "https") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://media.example.com/System/Info/Public"))
            } else {
                respond("""{"Id":"srv1"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        server.auth()
        val error = assertFailsWith<SignInError.Other> { repo().signIn("https://media.example.com", "admin", "admin") }
        assertEquals("The server redirected to an insecure http:// address. Sign-in stopped.", error.message)
        assertTrue(server.requests.none { it.url.encodedPath == "/Users/AuthenticateByName" })
    }

    @Test
    fun signInFollowsRedirectedPost() = runTest {
        server.publicInfo()
        server.on("/Users/AuthenticateByName") {
            respond("", HttpStatusCode.PermanentRedirect, headersOf(HttpHeaders.Location, "http://h/jf/Users/AuthenticateByName"))
        }
        server.json("/jf/Users/AuthenticateByName", """{"User":{"Id":"u1","Name":"admin"},"AccessToken":"tok","ServerId":"srv1"}""")
        val session = repo().signIn("http://h", "admin", "admin")
        assertEquals("tok", session.token)
        assertEquals("http://h/jf", session.serverUrl) // later calls go where sign-in went
        assertEquals(HttpMethod.Post, server.requests.last().method)
    }

    @Test
    fun onUnauthorizedClears() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")
        val before = server.requests.size

        repo.onUnauthorized(rejectedToken = "tok")

        assertNull(repo.session.value)
        assertNull(db.sessionDao().get())
        assertEquals(before, server.requests.size)
    }

    @Test
    fun staleRejectionKeepsNewerSession() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")
        repo.onUnauthorized(rejectedToken = "an-older-token")
        assertEquals("tok", repo.session.value?.token)
    }

    @Test
    fun rejectionSurvivesStorageFailure() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")
        val failing = object : SessionDao by db.sessionDao() {
            override suspend fun clear() = throw IllegalStateException("locked")
        }
        val repo2 = SessionRepository(failing, JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "d")) { null })
        repo2.load()
        repo2.onUnauthorized(rejectedToken = "tok")
        assertNull(repo2.session.value)
    }

    @Test
    fun loadRestoresSession() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")

        val fresh = SessionRepository(db.sessionDao(), JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "d")) { null })
        assertNull(fresh.session.value)
        fresh.load()
        assertEquals("tok", fresh.session.value?.token)
    }

    private fun download(id: String) = DownloadEntity(
        itemId = id, serverId = "srv1", userId = "u1", kind = "Movie", seriesId = null, seasonId = null,
        title = "T", sortKey = 0, metadataJson = "{}", mediaSourceId = null, container = "mkv",
        expectedBytes = 10, downloadedBytes = 0, state = DownloadState.Queued, error = null, createdAt = 1,
    )

    @Test
    fun aRejectedTokenIsClearedFromDiskEvenIfTheCallerIsCancelled() = runTest {
        val stored = SessionEntity(0, "http://h", "srv1", "u1", "admin", "tok")
        val dao = object : SessionDao {
            var row: SessionEntity? = stored
            override fun observe() = kotlinx.coroutines.flow.flowOf(row)
            override suspend fun get() = row
            override suspend fun upsert(session: SessionEntity) { row = session }
            override suspend fun clear() {
                kotlinx.coroutines.delay(100) // a slow disk
                row = null
            }
        }
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "dev1")) { null }
        val sessions = SessionRepository(dao, api)
        sessions.load()

        // A download hits the 401 and signs out; the session going away cancels that download's job.
        val job = launch { sessions.onUnauthorized("tok") }
        launch { sessions.session.first { it == null }; job.cancel() }
        advanceUntilIdle()

        assertNull(sessions.session.value)
        assertNull(dao.row, "the rejected session must not come back at the next launch")
    }

    @Test
    fun localServerAsksPermissionAndSignsInWhenAllowed() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Denied, promptResult = LocalNetworkPermission.Granted)
        val session = repo(localNetworkAccess = access).signIn("http://192.168.1.10:8096", "admin", "admin")
        assertEquals(1, access.prompts)
        assertEquals("http://192.168.1.10:8096", session.serverUrl)
    }

    @Test
    fun localServerDeniedReportsWhyInsteadOfUnreachable() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Denied, promptResult = LocalNetworkPermission.Denied)
        val error = assertFailsWith<SignInError.LocalNetworkDenied> {
            repo(localNetworkAccess = access).signIn("http://192.168.1.10:8096", "admin", "admin")
        }
        assertEquals(1, access.prompts)
        assertEquals(false, error.permanentlyDenied)
        assertTrue(error.message!!.contains("local network"))
        assertTrue(error.message!!.contains("Nearby devices in Settings"))
        assertTrue(server.requests.isEmpty(), "must not hit the server when denied")
    }

    @Test
    fun localServerPermanentlyDeniedSaysItIsBlocked() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Denied, promptResult = LocalNetworkPermission.PermanentlyDenied)
        val error = assertFailsWith<SignInError.LocalNetworkDenied> {
            repo(localNetworkAccess = access).signIn("http://nas.local:8096", "admin", "admin")
        }
        assertEquals(1, access.prompts)
        assertEquals(true, error.permanentlyDenied)
        assertTrue(error.message!!.contains("blocks"))
        assertTrue(error.message!!.contains("Nearby devices in Settings"))
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun internetServerWorksWithoutLocalNetworkPermission() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Denied, promptResult = LocalNetworkPermission.Denied)
        val session = repo(localNetworkAccess = access).signIn("https://media.example.com", "admin", "admin")
        assertEquals(0, access.prompts)
        assertEquals("https://media.example.com", session.serverUrl)
    }

    @Test
    fun aPublicNameThatLeadsHomeAsksForThePermission() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(
            current = LocalNetworkPermission.Denied, promptResult = LocalNetworkPermission.Granted,
            lookup = listOf(ResolvedAddress("192.168.1.10")),
        )
        repo(localNetworkAccess = access).signIn("https://media.example.com", "admin", "admin")
        assertEquals(1, access.prompts)
    }

    @Test
    fun aServerBehindAVpnWorksWithoutLocalNetworkPermission() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(
            current = LocalNetworkPermission.Denied, lookup = listOf(ResolvedAddress("192.168.1.10", outsideLan = true)),
        )
        repo(localNetworkAccess = access).signIn("http://192.168.1.10:8096", "admin", "admin")
        assertEquals(0, access.prompts)
    }

    @Test
    fun whenRefusedAnAddressOnTheInternetIsStillTried() = runTest {
        server.publicInfo(); server.auth()
        val both = listOf(ResolvedAddress("192.168.1.10"), ResolvedAddress("8.8.8.8"))
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Denied, lookup = both)
        assertEquals("https://media.example.com", repo(localNetworkAccess = access).signIn("https://media.example.com", "admin", "admin").serverUrl)
        assertEquals(1, access.prompts)

        server.on("/System/Info/Public") { throw IOException("down") }
        assertFailsWith<SignInError.LocalNetworkDenied> { repo(localNetworkAccess = access).signIn("https://media.example.com", "admin", "admin") }
    }

    @Test
    fun oncePermittedTheAddressIsNotLookedUp() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Granted, lookup = listOf(ResolvedAddress("192.168.1.10")))
        repo(localNetworkAccess = access).signIn("http://192.168.1.10:8096", "admin", "admin")
        assertEquals(0, access.lookups)
        assertEquals(0, access.prompts)
    }

    @Test
    fun loopbackServerWorksWithoutLocalNetworkPermission() = runTest {
        server.publicInfo(); server.auth()
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Denied, promptResult = LocalNetworkPermission.Denied)
        for (url in listOf("http://127.0.0.1:8150", "http://localhost:8150", "http://[::1]:8150")) {
            repo(localNetworkAccess = access).signIn(url, "admin", "admin")
        }
        assertEquals(0, access.prompts)
    }

    @Test
    fun permissionRevokedDuringSignInReportsLocalNetworkDenied() = runTest {
        val access = FakeLocalNetworkAccess(current = LocalNetworkPermission.Granted, promptResult = LocalNetworkPermission.Granted)
        server.on("/System/Info/Public") {
            access.current = LocalNetworkPermission.PermanentlyDenied
            throw IOException("EACCES")
        }
        val error = assertFailsWith<SignInError.LocalNetworkDenied> {
            repo(localNetworkAccess = access).signIn("http://192.168.1.10:8096", "admin", "admin")
        }
        assertTrue(error.permanentlyDenied)
    }
}

package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.inMemoryDb
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SessionRepositoryTest {
    private val db = inMemoryDb()
    private val server = MockServer()
    private lateinit var repo: SessionRepository

    private fun repo(): SessionRepository {
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "dev1")) {
            repo.session.value?.credentials()
        }
        repo = SessionRepository(db.sessionDao(), api)
        return repo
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
        assertNotNull(db.downloadDao().get("i1"))
        assertEquals("/Sessions/Logout", server.requests.last().url.encodedPath)
    }

    @Test
    fun onUnauthorizedClears() = runTest {
        server.publicInfo(); server.auth()
        repo().signIn("http://h", "admin", "admin")
        val before = server.requests.size

        repo.onUnauthorized()

        assertNull(repo.session.value)
        assertNull(db.sessionDao().get())
        assertEquals(before, server.requests.size)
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
}

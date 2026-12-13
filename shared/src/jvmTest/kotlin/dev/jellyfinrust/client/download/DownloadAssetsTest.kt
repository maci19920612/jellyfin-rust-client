package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.Owner
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.testSession
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadAssetsTest {
    private val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-assets-${System.nanoTime()}"))
    private val owner = Owner("srv1", "u1")

    @AfterTest
    fun cleanUp() = deleteTree(dirs.root)

    private fun deleteTree(path: Path) {
        val meta = SystemFileSystem.metadataOrNull(path) ?: return
        if (meta.isDirectory) SystemFileSystem.list(path).forEach(::deleteTree)
        SystemFileSystem.delete(path)
    }

    @Test
    fun aRedirectToAnotherHostDoesNotCarryTheToken() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val http = createHttpClient(
            MockEngine { request ->
                seen += request
                if (request.url.host == "h") {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://cdn.example.com/poster.jpg"))
                } else {
                    respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
                }
            },
        )

        DownloadAssets(http, dirs, ClientInfo("Test", "dev1")).fetch(testSession, StoredItem(movie("m1"), "m1", emptyList()), null)

        assertEquals(listOf("h", "cdn.example.com"), seen.map { it.url.host })
        assertNotNull(seen[0].headers[HttpHeaders.Authorization])
        assertNull(seen[1].headers[HttpHeaders.Authorization], "the token stays with the server")
        assertTrue(SystemFileSystem.exists(dirs.imageFile(owner, "m1")))
    }
}

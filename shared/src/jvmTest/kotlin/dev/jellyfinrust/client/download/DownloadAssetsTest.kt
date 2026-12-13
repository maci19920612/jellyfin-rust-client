package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.MediaStream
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
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun aSubtitleThatFailsToArriveKeepsTheCopySavedBefore() = runTest {
        val earlier = dirs.subtitleFile(owner, "m1", 2, "srt")
        SystemFileSystem.createDirectories(earlier.parent!!)
        SystemFileSystem.sink(earlier).buffered().use { it.write("1\n00:00:00,000 --> 00:00:01,000\nHello\n".encodeToByteArray()) }
        // The new copy can't be put in place (here a folder stands where it goes; a dropped body fails sooner).
        val blocked = dirs.subtitleFile(owner, "m1", 2, "vtt")
        SystemFileSystem.createDirectories(blocked)
        SystemFileSystem.sink(Path(blocked, "x")).buffered().use { it.write(byteArrayOf(1)) }
        val http = createHttpClient(
            MockEngine { request ->
                if ("/Subtitles/" in request.url.encodedPath) {
                    respond("WEBVTT\n\n", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/vtt")) // now WebVTT
                } else {
                    respond("", HttpStatusCode.NotFound)
                }
            },
        )
        val sub = MediaStream(index = 2, type = "Subtitle", codec = "srt", isExternal = true)

        DownloadAssets(http, dirs, ClientInfo("Test", "dev1")).fetch(testSession, StoredItem(movie("m1"), "m1", listOf(sub)), null)

        assertTrue(SystemFileSystem.exists(earlier), "the earlier copy still plays offline")
    }

    @Test
    fun aSubtitleSavedUnderAnotherExtensionReplacesTheEarlierCopy() = runTest {
        val earlier = dirs.subtitleFile(owner, "m1", 2, "srt")
        SystemFileSystem.createDirectories(earlier.parent!!)
        SystemFileSystem.sink(earlier).buffered().use { it.write("1\n".encodeToByteArray()) }
        val http = createHttpClient(
            MockEngine { request ->
                if ("/Subtitles/" in request.url.encodedPath) {
                    respond("WEBVTT\n\n", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/vtt"))
                } else {
                    respond("", HttpStatusCode.NotFound)
                }
            },
        )
        val sub = MediaStream(index = 2, type = "Subtitle", codec = "srt", isExternal = true)

        DownloadAssets(http, dirs, ClientInfo("Test", "dev1")).fetch(testSession, StoredItem(movie("m1"), "m1", listOf(sub)), null)

        assertTrue(SystemFileSystem.exists(dirs.subtitleFile(owner, "m1", 2, "vtt")))
        assertFalse(SystemFileSystem.exists(earlier), "one copy per subtitle, the one just saved")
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

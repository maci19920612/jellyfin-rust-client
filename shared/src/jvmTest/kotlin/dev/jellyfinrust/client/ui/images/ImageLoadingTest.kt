package dev.jellyfinrust.client.ui.images

import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.Owner
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import okio.Path.Companion.toPath
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ImageLoadingTest {
    @Test
    fun authIsAddedOnlyForTheSessionServer() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val base = createHttpClient(MockEngine { seen += it; respond("") })
        val client = imageHttpClient(base) { url -> if (url.startsWith("http://h:8096/")) "MediaBrowser Token=\"t\"" else null }

        client.get("http://h:8096/Items/i1/Images/Primary")
        client.get("http://elsewhere/x.jpg")

        assertEquals("MediaBrowser Token=\"t\"", seen[0].headers[HttpHeaders.Authorization])
        assertNull(seen[1].headers[HttpHeaders.Authorization])
    }

    @Test
    fun tokenIsNotCarriedThroughARedirectToAnotherHost() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val base = createHttpClient(
            MockEngine { request ->
                seen += request
                if (request.url.host == "h") {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://cdn.example.com/poster.jpg"))
                } else {
                    respond("")
                }
            },
        )
        val client = imageHttpClient(base) { url -> if (url.startsWith("http://h:8096/")) "MediaBrowser Token=\"t\"" else null }

        client.get("http://h:8096/Items/i1/Images/Primary")

        assertEquals(listOf("h", "cdn.example.com"), seen.map { it.url.host })
        assertNull(seen[1].headers[HttpHeaders.Authorization])
    }

    @Test
    fun tokenIsNotCarriedThroughARedirectOutOfTheServersPath() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val base = createHttpClient(
            MockEngine { request ->
                seen += request
                if (request.url.encodedPath.startsWith("/jellyfin/")) {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/other-app/x.jpg"))
                } else {
                    respond("")
                }
            },
        )
        val client = imageHttpClient(base) { url -> if (url.startsWith("https://host/jellyfin/")) "MediaBrowser Token=\"t\"" else null }

        client.get("https://host/jellyfin/Items/i1/Images/Primary")

        assertEquals(listOf("/jellyfin/Items/i1/Images/Primary", "/other-app/x.jpg"), seen.map { it.url.encodedPath })
        assertNull(seen[1].headers[HttpHeaders.Authorization])
    }

    @Test
    fun savedPosterLoadsFromItsPath() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val file = File(dirs.imageFile(Owner("srv1", "u1"), "m1").toString())
        file.parentFile.mkdirs()
        ImageIO.write(BufferedImage(30, 45, BufferedImage.TYPE_INT_RGB), "jpg", file)
        val http = createHttpClient(MockEngine { error("a saved poster needs no network") })
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs)

        // What the Downloads screen passes for a saved poster.
        val result = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(file.path.toPath()).build())

        assertIs<SuccessResult>(result)
        assertEquals(30, result.image.width)
        File(dirs.root.toString()).deleteRecursively()
    }

    private fun jpeg(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", out)
        return out.toByteArray()
    }

    private suspend fun fetchTogether(urls: List<String>, sizes: List<Int>): Pair<Int, List<Any>> = coroutineScope {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val gate = CompletableDeferred<Unit>()
        val engineRequests = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(
            MockEngine {
                engineRequests.incrementAndGet()
                gate.await()
                respond(jpeg(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
            },
        )
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs)
        val results = urls.zip(sizes).map { (url, size) ->
            async(Dispatchers.Default) {
                loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).size(size, size).build())
            }
        }
        // Let every request reach the fetcher before the engine answers.
        withContext(Dispatchers.Default) { delay(500) }
        gate.complete(Unit)
        val done = results.awaitAll()
        File(dirs.root.toString()).deleteRecursively()
        engineRequests.get() to done
    }

    @Test
    fun concurrentRequestsForTheSameUrlAtDifferentSizesShareOneFetch() = runTest {
        val (fetches, results) = fetchTogether(List(2) { "http://h/sheet.jpg" }, listOf(100, 200))
        assertEquals(1, fetches)
        assertEquals(2, results.count { it is SuccessResult })
    }

    @Test
    fun differentUrlsAreFetchedSeparately() = runTest {
        val (fetches, results) = fetchTogether(listOf("http://h/a.jpg", "http://h/b.jpg"), listOf(100, 100))
        assertEquals(2, fetches)
        assertEquals(2, results.count { it is SuccessResult })
    }

    @Test
    fun aMissingImageIsAskedAgainRatherThanRemembered() = runTest {
        // An untagged URL stays the same while the server makes the image later: a 404 must not stick.
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(
            MockEngine {
                if (answers.getAndIncrement() == 0) {
                    respond("", HttpStatusCode.NotFound, headersOf(HttpHeaders.CacheControl, "max-age=3600"))
                } else {
                    respond(jpeg(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
                }
            },
        )
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs)
        fun request() = ImageRequest.Builder(PlatformContext.INSTANCE).data("http://h/Items/e1/Images/Primary").memoryCachePolicy(coil3.request.CachePolicy.DISABLED).size(100, 100).build()

        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        assertIs<SuccessResult>(loader.execute(request()))
        assertEquals(2, answers.get())
        File(dirs.root.toString()).deleteRecursively()
    }
}

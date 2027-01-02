package dev.jellyfinrust.client.ui.images

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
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
import kotlinx.coroutines.asCoroutineDispatcher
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
    fun theMemoryCacheNeverExceedsWhatThePlatformWouldGiveIt() {
        // A budget phone's share of the heap (Coil 3.7: 20 % of the memory class, 15 % on low-RAM devices) is below the cap.
        assertEquals(48L * 1024 * 1024, imageMemoryCacheBytes(platformDefault = 48L * 1024 * 1024))
        assertEquals(64L * 1024 * 1024, imageMemoryCacheBytes(platformDefault = 512L * 1024 * 1024))
    }

    @Test
    fun theLoaderUsesThePlatformsShareOfMemoryWhenItIsSmall() {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val loader = buildImageLoader(
            PlatformContext.INSTANCE, createHttpClient(MockEngine { error("no network") }), dirs,
            platformMemoryBytes = { 10L * 1024 * 1024 },
        )
        assertEquals(10L * 1024 * 1024, loader.memoryCache!!.maxSize.toLong())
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
    fun sameImageAtDifferentCropsIsFetchedSeparately() = runTest {
        val (fetches, results) = fetchTogether(listOf("http://h/i/Images/Primary?fillWidth=150&fillHeight=225", "http://h/i/Images/Primary?fillWidth=264&fillHeight=148"), listOf(100, 100))
        assertEquals(2, fetches)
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
        var now = 0L
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs, nowMs = { now })
        fun request() = ImageRequest.Builder(PlatformContext.INSTANCE).data("http://h/Items/e1/Images/Primary").memoryCachePolicy(coil3.request.CachePolicy.DISABLED).size(100, 100).build()

        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        now += 61_000 // past the minute the app itself remembers a missing image
        assertIs<SuccessResult>(loader.execute(request()))
        assertEquals(2, answers.get())
        File(dirs.root.toString()).deleteRecursively()
    }

    private fun request(url: String = "http://h/Items/e1/Images/Primary") =
        ImageRequest.Builder(PlatformContext.INSTANCE).data(url).memoryCachePolicy(coil3.request.CachePolicy.DISABLED).size(100, 100).build()

    /** A 404 kept on disk by an older build, which cached every answer. */
    private suspend fun seedCachedNotFound(dirs: AppDirs) {
        val old = createHttpClient(MockEngine { respond("", HttpStatusCode.NotFound, headersOf(HttpHeaders.CacheControl, "max-age=3600")) })
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .components { add(coil3.network.ktor3.KtorNetworkFetcherFactory(httpClient = { old })) }
            .diskCache { coil3.disk.DiskCache.Builder().directory(dirs.imageCache.toString().toPath()).build() }
            .build()
        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        loader.shutdown()
    }

    @Test
    fun aNotFoundKeptOnDiskByAnOlderBuildIsAskedAgainAndReplaced() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        seedCachedNotFound(dirs)
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(MockEngine { answers.incrementAndGet(); respond(jpeg(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg")) })
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs)

        assertIs<SuccessResult>(loader.execute(request()))
        assertEquals(1, answers.get())
        // Replaced by the image: nothing more to fetch.
        assertIs<SuccessResult>(loader.execute(request()))
        assertEquals(1, answers.get())
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun aKeptNotFoundTheServerStillAnswersWithDoesNotLockTheEntry() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        seedCachedNotFound(dirs)
        var now = 0L
        val found = java.util.concurrent.atomic.AtomicBoolean(false)
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(
            MockEngine {
                answers.incrementAndGet()
                if (found.get()) respond(jpeg(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg")) else respond("", HttpStatusCode.NotFound)
            },
        )
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs, nowMs = { now })

        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        found.set(true)
        now += 120_000
        assertIs<SuccessResult>(loader.execute(request()))
        assertEquals(2, answers.get())
        assertIs<SuccessResult>(loader.execute(request()))
        assertEquals(2, answers.get())
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun onlyANotFoundIsRememberedNotAServerError() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(MockEngine { answers.incrementAndGet(); respond("", HttpStatusCode.InternalServerError) })
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs, nowMs = { 0L })

        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        assertEquals(2, answers.get())
        File(dirs.root.toString()).deleteRecursively()
    }

    private fun notFoundRequest(i: Int) = request("http://h/Items/i$i/Images/Primary")

    @Test
    fun exactlyTheNewest512MissingImagesAreRemembered() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(MockEngine { answers.incrementAndGet(); respond("", HttpStatusCode.NotFound) })
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs, nowMs = { 0L })

        repeat(513) { loader.execute(notFoundRequest(it)) }
        assertEquals(513, answers.get())
        for (i in 1..512) loader.execute(notFoundRequest(i))
        assertEquals(513, answers.get(), "i1..i512 are all still remembered")
        loader.execute(notFoundRequest(0))
        assertEquals(514, answers.get(), "i0, the oldest, was dropped")
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun aMissingImageAskedAgainAndNotFoundAgainMovesToTheBack() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        var now = 0L
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(MockEngine { answers.incrementAndGet(); respond("", HttpStatusCode.NotFound) })
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs, nowMs = { now })

        loader.execute(notFoundRequest(0))
        now = 30_000
        for (i in 1..511) loader.execute(notFoundRequest(i))
        now = 61_000 // i0 has expired, the rest have not
        loader.execute(notFoundRequest(0)) // asked again, 404 again: recorded last
        assertEquals(513, answers.get())
        loader.execute(notFoundRequest(512)) // one over the cap: drops the oldest record, i1
        assertEquals(514, answers.get())
        loader.execute(notFoundRequest(0))
        assertEquals(514, answers.get(), "i0 was recorded last and is still remembered")
        loader.execute(notFoundRequest(1))
        assertEquals(515, answers.get(), "i1 was dropped")
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun aMissingImageIsNotAskedForAgainWithinAMinute() = runTest {
        // Scrolling back and forth must not repeat a 404: on rust-impl each one can re-run a frame grab.
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        var now = 1_000L
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(MockEngine { answers.incrementAndGet(); respond("", HttpStatusCode.NotFound) })
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs, nowMs = { now })

        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        now += 30_000
        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        assertEquals(1, answers.get())
        assertEquals(1, answers.get())
        assertIs<coil3.request.ErrorResult>(loader.execute(request("http://h/Items/e2/Images/Primary")))
        assertEquals(2, answers.get()) // another URL is asked
        now += 31_000
        assertIs<coil3.request.ErrorResult>(loader.execute(request()))
        assertEquals(3, answers.get()) // after the minute, asked again
        File(dirs.root.toString()).deleteRecursively()
    }

    private fun solidJpeg(rgb: Int, width: Int = 30, height: Int = 45): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) img.setRGB(x, y, rgb)
        return java.io.ByteArrayOutputStream().use { out ->
            ImageIO.write(img, "jpg", out)
            out.toByteArray()
        }
    }

    private fun writeSavedPoster(dirs: AppDirs, itemId: String, rgb: Int = 0xDC143C, width: Int = 30, height: Int = 45): File {
        val file = File(dirs.imageFile(Owner("srv1", "u1"), itemId).toString())
        file.parentFile.mkdirs()
        file.writeBytes(solidJpeg(rgb, width, height))
        return file
    }

    @Test
    fun fallbackImageLoadsSavedPosterOfflineWithoutHittingNetwork() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val saved = writeSavedPoster(dirs, "m1", width = 30, height = 45)
        val networkCalls = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(MockEngine { networkCalls.incrementAndGet(); respond("", HttpStatusCode.InternalServerError) })
        val loader = buildImageLoader(
            PlatformContext.INSTANCE, http, dirs,
            localImage = { id -> if (id == "m1") saved.path else null },
            isOffline = { true },
        )

        val result = loader.execute(
            ImageRequest.Builder(PlatformContext.INSTANCE)
                .data(FallbackImage("http://h/Items/m1/Images/Primary?fillWidth=400&fillHeight=600", "m1"))
                .build(),
        )

        assertIs<SuccessResult>(result)
        assertEquals(30, result.image.width)
        assertEquals(0, networkCalls.get(), "offline cache miss must not hit the network")
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun fallbackImageLooksUpSavedPosterOnIoDispatcher() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val saved = writeSavedPoster(dirs, "m1")
        val http = createHttpClient(MockEngine { error("offline") })
        val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "test-io-thread") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val lookupThread = java.util.concurrent.atomic.AtomicReference<String>()
        try {
            val loader = buildImageLoader(
                PlatformContext.INSTANCE, http, dirs,
                localImage = { id ->
                    lookupThread.set(Thread.currentThread().name)
                    if (id == "m1") saved.path else null
                },
                isOffline = { true },
                ioContext = ioDispatcher,
            )

            val result = loader.execute(
                ImageRequest.Builder(PlatformContext.INSTANCE)
                    .data(FallbackImage("http://h/Items/m1/Images/Primary?fillWidth=400&fillHeight=600", "m1"))
                    .build(),
            )

            assertIs<SuccessResult>(result)
            assertEquals("test-io-thread", lookupThread.get())
        } finally {
            ioDispatcher.close()
            File(dirs.root.toString()).deleteRecursively()
        }
    }

    @Test
    fun fallbackImageLoadsSizedNetworkImageWhenOnlineWithoutCheckingDisk() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val saved = writeSavedPoster(dirs, "m1", width = 30, height = 45)
        val requested = mutableListOf<String>()
        val http = createHttpClient(
            MockEngine {
                requested += it.url.toString()
                respond(solidJpeg(0x1450DC, width = 60, height = 90), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
            },
        )
        val localCalls = java.util.concurrent.atomic.AtomicInteger()
        val loader = buildImageLoader(
            PlatformContext.INSTANCE, http, dirs,
            localImage = { localCalls.incrementAndGet(); saved.path },
            isOffline = { false },
        )
        val url = "http://h/Items/m1/Images/Primary?fillWidth=400&fillHeight=600"

        val result = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(FallbackImage(url, "m1")).build())

        assertIs<SuccessResult>(result)
        assertEquals(60, result.image.width)
        assertEquals(listOf(url), requested)
        assertEquals(0, localCalls.get())
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun fallbackImageFallsBackOnNetworkFailureAndDoesNotPoisonUrlCache() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val saved = writeSavedPoster(dirs, "m1", width = 30, height = 45)
        var online = false
        val http = createHttpClient(
            MockEngine {
                if (online) {
                    respond(solidJpeg(0x1450DC, width = 60, height = 90), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
                } else {
                    throw java.io.IOException("unreachable")
                }
            },
        )
        val loader = buildImageLoader(
            PlatformContext.INSTANCE, http, dirs,
            localImage = { id -> if (id == "m1") saved.path else null },
            isOffline = { false }, // simulates server going down before Connectivity flips to Offline
        )
        val url = "http://h/Items/m1/Images/Primary?fillWidth=400&fillHeight=600"

        val offlineResult = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(FallbackImage(url, "m1")).build())
        assertIs<SuccessResult>(offlineResult)
        assertEquals(30, offlineResult.image.width)

        // Once back online, the URL itself must still load the sized network image (not the saved fallback).
        online = true
        val onlineResult = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(FallbackImage(url, "m1")).build())
        assertIs<SuccessResult>(onlineResult)
        assertEquals(60, onlineResult.image.width)
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun fallbackImageReturnsCachedSizedImageWhenOfflineWithoutTouchingLocalPoster() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val saved = writeSavedPoster(dirs, "m1", width = 30, height = 45)
        var offline = false
        val networkCalls = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(
            MockEngine {
                networkCalls.incrementAndGet()
                if (offline) throw java.io.IOException("offline")
                respond(
                    solidJpeg(0x1450DC, width = 60, height = 90),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType to listOf("image/jpeg"), HttpHeaders.CacheControl to listOf("max-age=0")),
                )
            },
        )
        val localCalls = java.util.concurrent.atomic.AtomicInteger()
        val loader = buildImageLoader(
            PlatformContext.INSTANCE, http, dirs,
            localImage = { localCalls.incrementAndGet(); saved.path },
            isOffline = { offline },
        )
        val url = "http://h/Items/m1/Images/Primary?fillWidth=400&fillHeight=600"

        // Load once online to populate disk cache.
        val first = loader.execute(
            ImageRequest.Builder(PlatformContext.INSTANCE).data(FallbackImage(url, "m1")).memoryCachePolicy(CachePolicy.DISABLED).build(),
        )
        assertIs<SuccessResult>(first)
        assertEquals(60, first.image.width)
        assertEquals(1, networkCalls.get())

        // Offline, the disk-cached sized image serves directly without network or local fallback.
        offline = true
        val cached = loader.execute(
            ImageRequest.Builder(PlatformContext.INSTANCE).data(FallbackImage(url, "m1")).memoryCachePolicy(CachePolicy.DISABLED).build(),
        )
        assertIs<SuccessResult>(cached)
        assertEquals(60, cached.image.width)
        assertEquals(1, networkCalls.get())
        assertEquals(0, localCalls.get())
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun offlineAnImageWithoutASavedPosterIsStillAskedFor() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val marked = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(
            MockEngine {
                if (it.headers["X-Cache-Only"] != null) marked.incrementAndGet()
                respond(solidJpeg(0x1450DC, width = 60, height = 90), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
            },
        )
        // Offline may be out of date: the server answers here.
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs, localImage = { null }, isOffline = { true })
        for (model in listOf("http://h/1", FallbackImage("http://h/2", fallbackItemId = null), FallbackImage("http://h/3", "m1"))) {
            val result = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(model).build())
            assertIs<SuccessResult>(result, "$model")
            assertEquals(60, result.image.width)
        }
        assertEquals(0, marked.get(), "the mark for a cache-only request must not leave the app")
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun anotherAttemptAtALoadedImageComesFromTheMemoryCache() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val http = createHttpClient(
            MockEngine {
                asked.incrementAndGet()
                respond(solidJpeg(0x1450DC), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
            },
        )
        val loader = buildImageLoader(PlatformContext.INSTANCE, http, dirs)
        suspend fun load(attempt: Int) = assertIs<SuccessResult>(
            loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(FallbackImage("http://h/1", null, attempt)).build()),
        )
        load(0)
        assertEquals(coil3.decode.DataSource.MEMORY_CACHE, load(1).dataSource)
        assertEquals(1, asked.get())
        File(dirs.root.toString()).deleteRecursively()
    }

    @Test
    fun fallbackImageReturnsErrorWhenNoSavedPosterExists() = runTest {
        val dirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-img-${System.nanoTime()}"))
        val http = createHttpClient(MockEngine { error("offline") })
        val loader = buildImageLoader(
            PlatformContext.INSTANCE, http, dirs,
            localImage = { null },
            isOffline = { true },
        )

        val result = loader.execute(
            ImageRequest.Builder(PlatformContext.INSTANCE)
                .data(FallbackImage("http://h/Items/m1/Images/Primary?fillWidth=400&fillHeight=600", "m1"))
                .build(),
        )

        assertIs<ErrorResult>(result)
        File(dirs.root.toString()).deleteRecursively()
    }
}

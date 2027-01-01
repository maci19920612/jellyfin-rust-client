package dev.jellyfinrust.client.ui.images

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.intercept.Interceptor
import coil3.network.CacheStrategy
import coil3.network.HttpException
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.NetworkRequest
import coil3.network.NetworkHeaders
import coil3.network.NetworkResponse
import coil3.network.httpHeaders
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.network.ktor3.KtorNetworkFetcherFactory
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import okio.Path
import okio.Path.Companion.toPath
import kotlin.coroutines.CoroutineContext
import kotlin.time.TimeSource

private val start = TimeSource.Monotonic.markNow()
private val monotonicMs: () -> Long = { start.elapsedNow().inWholeMilliseconds }

private const val MEMORY_CACHE_BYTES = 64L * 1024 * 1024

/** Coil's own share of what the device allows an app (20 % of the memory class on Android in Coil 3.7, 15 % on a low-RAM device). */
internal fun coilMemoryShare(context: PlatformContext): Long = MemoryCache.Builder().maxSizePercent(context).build().maxSize.toLong()

/**
 * The decoded-image memory cache: the platform's share up to 64 MB. Bitmaps are native memory from
 * API 26, so this is not the Java heap, but a fixed 64 MB is still a large part of a budget tablet's RAM.
 */
internal fun imageMemoryCacheBytes(platformDefault: Long): Long = platformDefault.coerceAtMost(MEMORY_CACHE_BYTES)
private const val DISK_CACHE_BYTES = 200L * 1024 * 1024

/**
 * An HTTP client for images that adds the session's auth header to requests for the session's
 * server only ([authFor] returns null for any other URL), so the token never leaves for other hosts.
 * A redirect doesn't carry it out either: every request sent, redirects included, loses the header
 * when its URL is outside the server.
 */
fun imageHttpClient(base: HttpClient, authFor: (url: String) -> String?): HttpClient = base.config {
    install(
        createClientPlugin("ServerAuth") {
            onRequest { request, _ ->
                if (request.headers[HttpHeaders.Authorization] == null) {
                    authFor(request.url.buildString())?.let { request.headers.append(HttpHeaders.Authorization, it) }
                }
            }
            // Runs for every request sent, redirects included: one leaving the server's path loses the token.
            on(Send) { request ->
                if (authFor(request.url.buildString()) == null) request.headers.remove(HttpHeaders.Authorization)
                proceed(request)
            }
        },
    )
}

/**
 * Coil's default caching, except that only a successful answer is kept. An untagged image URL
 * stays the same while the server makes the image later, so a 404 kept on disk would hide it for good.
 * A 404 an older build kept is not used either: it goes back to the server.
 */
@OptIn(ExperimentalCoilApi::class)
internal class SuccessOnlyCacheStrategy(private val isOffline: () -> Boolean = { false }) : CacheStrategy {
    override suspend fun read(cacheResponse: NetworkResponse, networkRequest: NetworkRequest, options: Options): CacheStrategy.ReadResult =
        if (cacheResponse.code in 200..299) {
            // While offline, the kept copy as it is, rather than a conditional request to a server that is gone.
            if (isOffline()) CacheStrategy.ReadResult(cacheResponse)
            else CacheStrategy.DEFAULT.read(cacheResponse, networkRequest, options)
        } else {
            CacheStrategy.ReadResult(networkRequest)
        }

    override suspend fun write(cacheResponse: NetworkResponse?, networkRequest: NetworkRequest, networkResponse: NetworkResponse, options: Options): CacheStrategy.WriteResult = when {
        // A 304 answers the conditional request DEFAULT.read makes for a kept image; DEFAULT merges it.
        networkResponse.code in 200..299 || networkResponse.code == 304 -> CacheStrategy.DEFAULT.write(cacheResponse, networkRequest, networkResponse, options)
        // With an entry on disk, Coil still holds its snapshot open: writing the answer over it
        // closes it (disabling the write would leave it locked, and every later load would fetch again).
        cacheResponse != null -> CacheStrategy.WriteResult(networkResponse)
        else -> CacheStrategy.WriteResult.DISABLED
    }
}

/**
 * Remembers for [ttlMs] that an image was not found, so scrolling back and forth does not ask again
 * (on rust-impl every ask may re-run a frame grab). Only in memory: the next start asks anew.
 */
internal class NotFoundMemory(private val nowMs: () -> Long, private val ttlMs: Long = NOT_FOUND_TTL_MS) : Interceptor {
    /** In order of each URL's last 404, oldest first: the oldest goes when more than [MAX_REMEMBERED] are held. */
    private val expiry = LinkedHashMap<String, Long>()
    private val lock = Mutex()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val key = chain.request.data as? String ?: return chain.proceed()
        val remembered = lock.withLock { expiry[key]?.let { it > nowMs() } == true }
        if (remembered) return ErrorResult(null, chain.request, HttpException(NetworkResponse(code = 404)))
        val result = chain.proceed()
        if (result is ErrorResult && (result.throwable as? HttpException)?.response?.code == 404) {
            lock.withLock {
                expiry.remove(key) // re-added last, so an asked-again URL is not the next dropped
                expiry[key] = nowMs() + ttlMs
                if (expiry.size > MAX_REMEMBERED) expiry.remove(expiry.keys.first())
            }
        }
        return result
    }

    private companion object {
        const val NOT_FOUND_TTL_MS = 60_000L
        const val MAX_REMEMBERED = 512
    }
}

/**
 * An image of the server at [url], and the item whose saved download poster stands in when the server
 * can't send it; null when there is none. A higher [attempt] makes it a new request to a screen that
 * shows the last one's outcome (see [ServerImage]); the caches only know [url].
 */
data class FallbackImage(val url: String, val fallbackItemId: String?, val attempt: Int = 0)

/**
 * Loads a [FallbackImage]: the server's image first, from the caches or the network, and the saved
 * poster if that fails. While [isOffline] the saved poster doesn't wait for the network to fail: it
 * shows when the caches don't have the image. An item without a saved poster is asked for all the same, as the
 * server may be back before the app knows. The saved poster loads under its own key, so it never
 * takes the place of the server's image in the caches. It is looked up on [ioContext].
 */
internal class LocalFallbackInterceptor(
    private val localImage: (String) -> String?,
    private val isOffline: () -> Boolean,
    private val ioContext: CoroutineContext = Dispatchers.IO,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val target = chain.request.data as? FallbackImage ?: return chain.proceed()
        val request = chain.request.newBuilder().data(target.url).build()
        if (target.fallbackItemId == null) return chain.withRequest(request).proceed()
        if (isOffline()) {
            val cached = chain.withRequest(request.newBuilder().httpHeaders(CACHE_ONLY).build()).proceed()
            if (cached is SuccessResult) return cached
            savedPoster(chain, target.fallbackItemId)?.let { return it }
            return chain.withRequest(request).proceed()
        }
        val answer = chain.withRequest(request).proceed()
        if (answer is SuccessResult) return answer
        return savedPoster(chain, target.fallbackItemId) ?: answer
    }

    private suspend fun savedPoster(chain: Interceptor.Chain, itemId: String): SuccessResult? {
        val path = withContext(ioContext) { localImage(itemId) } ?: return null
        return chain.withRequest(chain.request.newBuilder().data(path.toPath()).build()).proceed() as? SuccessResult
    }
}

/** Whether [result] is a saved poster that stands in for the server's image ([LocalFallbackInterceptor]). */
internal fun isSavedPoster(result: SuccessResult): Boolean = result.request.data is Path

private const val CACHE_ONLY_HEADER = "X-Cache-Only"
private val CACHE_ONLY = NetworkHeaders.Builder().set(CACHE_ONLY_HEADER, "1").build()

/**
 * Refuses a request marked [CACHE_ONLY] when Coil has no kept copy and turns to the network. Coil's own
 * way, a disabled `networkCachePolicy`, only adds a header that Ktor ignores.
 */
private fun cacheOnlyClient(base: HttpClient): HttpClient = base.config {
    install(
        createClientPlugin("CacheOnly") {
            onRequest { request, _ ->
                if (request.headers[CACHE_ONLY_HEADER] != null) throw IOException("Not in the image cache")
            }
        },
    )
}

/** Coil with bounded caches: images are requested at display size, so these hold many posters. */
@OptIn(ExperimentalCoilApi::class)
fun buildImageLoader(
    context: PlatformContext,
    http: HttpClient,
    dirs: AppDirs,
    nowMs: () -> Long = monotonicMs,
    /** What the platform would give the memory cache; injected so a test can stand in for a small device. */
    platformMemoryBytes: (PlatformContext) -> Long = ::coilMemoryShare,
    /** The saved download image path for an item id for the current user, or null. Called on [ioContext]. */
    localImage: (String) -> String? = { null },
    /** True while the server counts as unreachable: a saved poster then shows without waiting for the network. */
    isOffline: () -> Boolean = { false },
    ioContext: CoroutineContext = Dispatchers.IO,
): ImageLoader {
    val networkHttp = cacheOnlyClient(http)
    return ImageLoader.Builder(context)
        .components {
            add(LocalFallbackInterceptor(localImage, isOffline, ioContext))
            add(NotFoundMemory(nowMs))
            add(
                KtorNetworkFetcherFactory(
                    httpClient = { networkHttp },
                    cacheStrategy = { SuccessOnlyCacheStrategy(isOffline) },
                    concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
                ),
            )
        }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(imageMemoryCacheBytes(platformMemoryBytes(context))).build() }
        .diskCache { DiskCache.Builder().directory(dirs.imageCache.toString().toPath()).maxSizeBytes(DISK_CACHE_BYTES).build() }
        .build()
}

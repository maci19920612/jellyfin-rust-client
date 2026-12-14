package dev.jellyfinrust.client.ui.images

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.CacheStrategy
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.request.Options
import coil3.network.ktor3.KtorNetworkFetcherFactory
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import okio.Path.Companion.toPath

private const val MEMORY_CACHE_BYTES = 64L * 1024 * 1024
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
 */
@OptIn(ExperimentalCoilApi::class)
internal object SuccessOnlyCacheStrategy : CacheStrategy {
    override suspend fun read(cacheResponse: NetworkResponse, networkRequest: NetworkRequest, options: Options) =
        CacheStrategy.DEFAULT.read(cacheResponse, networkRequest, options)

    override suspend fun write(cacheResponse: NetworkResponse?, networkRequest: NetworkRequest, networkResponse: NetworkResponse, options: Options) =
        if (networkResponse.code in 200..299 || networkResponse.code == 304) {
            CacheStrategy.DEFAULT.write(cacheResponse, networkRequest, networkResponse, options)
        } else {
            CacheStrategy.WriteResult.DISABLED
        }
}

/** Coil with bounded caches: images are requested at display size, so these hold many posters. */
@OptIn(ExperimentalCoilApi::class)
fun buildImageLoader(context: PlatformContext, http: HttpClient, dirs: AppDirs): ImageLoader =
    ImageLoader.Builder(context)
        .components { add(KtorNetworkFetcherFactory(httpClient = { http }, cacheStrategy = { SuccessOnlyCacheStrategy }, concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() })) }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(MEMORY_CACHE_BYTES).build() }
        .diskCache { DiskCache.Builder().directory(dirs.imageCache.toString().toPath()).maxSizeBytes(DISK_CACHE_BYTES).build() }
        .build()

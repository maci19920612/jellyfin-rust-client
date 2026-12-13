package dev.jellyfinrust.client.ui.images

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import okio.Path.Companion.toPath

private const val MEMORY_CACHE_BYTES = 64L * 1024 * 1024
private const val DISK_CACHE_BYTES = 200L * 1024 * 1024

/**
 * An HTTP client for images that adds the session's auth header to requests for the session's
 * server only ([authFor] returns null for any other URL), so the token never leaves for other hosts.
 * A redirect to another host doesn't carry it either: Ktor's HttpRedirect drops Authorization on
 * cross-authority redirects (pinned by ImageLoadingTest.tokenIsNotCarriedThroughARedirectToAnotherHost).
 */
fun imageHttpClient(base: HttpClient, authFor: (url: String) -> String?): HttpClient = base.config {
    install(
        createClientPlugin("ServerAuth") {
            onRequest { request, _ ->
                if (request.headers[HttpHeaders.Authorization] == null) {
                    authFor(request.url.buildString())?.let { request.headers.append(HttpHeaders.Authorization, it) }
                }
            }
        },
    )
}

/** Coil with bounded caches: images are requested at display size, so these hold many posters. */
fun buildImageLoader(context: PlatformContext, http: HttpClient, dirs: AppDirs): ImageLoader =
    ImageLoader.Builder(context)
        .components { add(KtorNetworkFetcherFactory(httpClient = { http })) }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(MEMORY_CACHE_BYTES).build() }
        .diskCache { DiskCache.Builder().directory(dirs.imageCache.toString().toPath()).maxSizeBytes(DISK_CACHE_BYTES).build() }
        .build()

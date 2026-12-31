package dev.jellyfinrust.client.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websocket.WebSockets

/** The HTTP engine of the current platform. */
expect val platformEngine: HttpClientEngineFactory<*>

/**
 * One client for API calls, images and downloads. No overall request timeout, so long downloads
 * keep going; a stalled connection still fails after 30 s without data.
 */
fun createHttpClient(engine: HttpClientEngineFactory<*>): HttpClient = HttpClient(engine) { configure() }

fun createHttpClient(engine: HttpClientEngine): HttpClient = HttpClient(engine) { configure() }

private fun io.ktor.client.HttpClientConfig<*>.configure() {
    expectSuccess = false
    // GET and HEAD only (JellyfinApi.authenticate follows its own POST redirects); never https to http.
    install(HttpRedirect) {
        allowHttpsDowngrade = false
    }
    install(HttpTimeout) {
        connectTimeoutMillis = 10_000
        socketTimeoutMillis = 30_000
    }
    install(WebSockets) // JellyfinApi.listen
}

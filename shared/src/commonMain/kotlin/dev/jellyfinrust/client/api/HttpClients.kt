package dev.jellyfinrust.client.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpTimeout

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
    // Follow redirects for POST too (a proxy may move /Users/AuthenticateByName); never from https to http.
    install(HttpRedirect) {
        checkHttpMethod = false
        allowHttpsDowngrade = false
    }
    install(HttpTimeout) {
        connectTimeoutMillis = 10_000
        socketTimeoutMillis = 30_000
    }
}

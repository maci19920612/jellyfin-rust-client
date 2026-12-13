package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray

/**
 * Follows a server URL's redirects in the app, sending the headers (the token) only while they stay
 * on the server's origin (scheme, host and port). The player's own HTTP client would send them to
 * every redirect target, a CDN's included.
 *
 * Requests go through a client of their own on [engine] that follows no redirects.
 */
class SameOriginRedirects(private val engine: HttpClientEngine) {
    /**
     * Where the player should open [source]: the URL its redirects lead to, with the headers only
     * if that URL is still on the same origin. Only the server is asked (for one byte); a URL on
     * another origin is handed over unopened, without the headers. A server error is left for the
     * player to report.
     *
     * @throws ApiException.Network when the server can't be reached.
     */
    suspend fun resolve(source: PlaybackSource.Remote): PlaybackSource.Remote = client { http ->
        var url = Url(source.url)
        repeat(MAX_REDIRECTS) {
            val next = http.prepareGet(url) {
                source.headers.forEach { (name, value) -> header(name, value) }
                header(HttpHeaders.Range, "bytes=0-0") // the redirect is all that's wanted, not the film
            }.execute { response -> redirectTarget(url, response) } // leaves the body unread
                ?: return@client PlaybackSource.Remote(url.toString(), source.headers)
            if (!sameOrigin(next, url)) return@client PlaybackSource.Remote(next.toString(), emptyMap())
            url = next
        }
        throw tooManyRedirects()
    }

    /**
     * Downloads [url], at most [maxBytes], sending [headers] only within its origin. `null` when
     * the server refuses or the file is larger.
     *
     * @throws ApiException.Network when the server can't be reached.
     */
    suspend fun download(url: String, headers: Map<String, String>, maxBytes: Long): ByteArray? = client { http ->
        val origin = Url(url)
        var current = origin
        repeat(MAX_REDIRECTS) {
            val result = http.prepareGet(current) {
                if (sameOrigin(current, origin)) headers.forEach { (name, value) -> header(name, value) }
            }.execute { response ->
                redirectTarget(current, response)?.let { return@execute Download.Redirect(it) }
                if (!response.status.isSuccess()) return@execute Download.Done(null)
                val bytes = response.bodyAsChannel().readBuffer(maxBytes + 1).readByteArray()
                Download.Done(bytes.takeIf { it.size <= maxBytes })
            }
            when (result) {
                is Download.Done -> return@client result.bytes
                is Download.Redirect -> current = result.url
            }
        }
        throw tooManyRedirects()
    }

    private sealed interface Download {
        class Done(val bytes: ByteArray?) : Download
        class Redirect(val url: Url) : Download
    }

    private suspend fun <T> client(block: suspend (HttpClient) -> T): T {
        // Shares the engine without owning it: closing this client leaves the engine open.
        val http = HttpClient(engine) {
            expectSuccess = false
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = TIMEOUT_MS
                requestTimeoutMillis = TIMEOUT_MS
            }
        }
        return try {
            block(http)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException.Network(e)
        } finally {
            http.close()
        }
    }

    private fun redirectTarget(from: Url, response: HttpResponse): Url? {
        if (response.status !in REDIRECTS) return null
        val location = response.headers[HttpHeaders.Location] ?: return null
        // A relative Location resolves against the request's URL, whose query doesn't carry over.
        return URLBuilder(from).apply { parameters.clear() }.takeFrom(location).build()
    }

    private fun tooManyRedirects() = ApiException.InvalidResponse(IllegalStateException("Too many redirects"))

    private companion object {
        const val MAX_REDIRECTS = 10
        const val TIMEOUT_MS = 10_000L
        val REDIRECTS = setOf(
            HttpStatusCode.MovedPermanently, HttpStatusCode.Found, HttpStatusCode.SeeOther,
            HttpStatusCode.TemporaryRedirect, HttpStatusCode.PermanentRedirect,
        )
    }
}

/** Scheme, host and port all match (a default port counts as given). */
internal fun sameOrigin(a: Url, b: Url): Boolean =
    a.protocol.name.equals(b.protocol.name, ignoreCase = true) &&
        a.host.equals(b.host, ignoreCase = true) &&
        a.port == b.port

package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SameOriginRedirectsTest {
    private val auth = mapOf("Authorization" to "MediaBrowser Token=\"secret\"")
    private val requests = mutableListOf<HttpRequestData>()
    private val routes = mutableMapOf<String, suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData>()
    private val engine = MockEngine { request ->
        requests += request
        routes[request.url.toString()]?.invoke(this, request) ?: respond("", HttpStatusCode.NotFound)
    }
    private val redirects = SameOriginRedirects(engine)

    private fun redirect(from: String, to: String, status: HttpStatusCode = HttpStatusCode.Found) {
        routes[from] = { respond("", status, headersOf(HttpHeaders.Location, to)) }
    }

    private fun video(url: String) {
        routes[url] = { respond(ByteArray(1), HttpStatusCode.PartialContent) }
    }

    private fun requestsTo(host: String) = requests.filter { it.url.host == host }

    @Test
    fun aStreamThatDoesntRedirectKeepsItsUrlAndHeaders() = runTest {
        video("http://h/Videos/m1/stream?static=true")
        val source = PlaybackSource.Remote("http://h/Videos/m1/stream?static=true", auth)
        assertEquals(source, redirects.resolve(source))
        val probe = requests.single()
        assertEquals("MediaBrowser Token=\"secret\"", probe.headers[HttpHeaders.Authorization])
        assertEquals("bytes=0-0", probe.headers[HttpHeaders.Range]) // asks for one byte, not the film
    }

    @Test
    fun aRedirectWithinTheServerKeepsTheHeaders() = runTest {
        redirect("http://h/Videos/m1/stream?static=true", "/media/m1.mkv")
        video("http://h/media/m1.mkv")
        val resolved = redirects.resolve(PlaybackSource.Remote("http://h/Videos/m1/stream?static=true", auth))
        assertEquals(PlaybackSource.Remote("http://h/media/m1.mkv", auth), resolved)
        assertTrue(requests.all { it.headers[HttpHeaders.Authorization] != null })
    }

    @Test
    fun aRedirectToAnotherOriginGivesThePlayerThatUrlWithoutTheToken() = runTest {
        redirect("http://h/Videos/m1/stream?static=true", "https://cdn.example/signed/m1.mkv?sig=abc", HttpStatusCode.TemporaryRedirect)
        val resolved = redirects.resolve(PlaybackSource.Remote("http://h/Videos/m1/stream?static=true", auth))
        assertEquals(PlaybackSource.Remote("https://cdn.example/signed/m1.mkv?sig=abc", emptyMap()), resolved)
        assertEquals(emptyList(), requestsTo("cdn.example")) // the app doesn't go there either
    }

    @Test
    fun aRelativeRedirectDoesntKeepTheOldQuery() = runTest {
        redirect("http://h/Videos/m1/stream?static=true&mediaSourceId=ms1", "files/m1.mkv?part=1")
        video("http://h/Videos/m1/files/m1.mkv?part=1")
        val resolved = redirects.resolve(PlaybackSource.Remote("http://h/Videos/m1/stream?static=true&mediaSourceId=ms1", auth))
        assertEquals("http://h/Videos/m1/files/m1.mkv?part=1", resolved.url)
    }

    @Test
    fun anotherPortOrSchemeIsAnotherOrigin() = runTest {
        redirect("http://h/a", "http://h:8096/a")
        redirect("http://h/b", "https://h/b")
        assertEquals(PlaybackSource.Remote("http://h:8096/a", emptyMap()), redirects.resolve(PlaybackSource.Remote("http://h/a", auth)))
        assertEquals(PlaybackSource.Remote("https://h/b", emptyMap()), redirects.resolve(PlaybackSource.Remote("http://h/b", auth)))
    }

    @Test
    fun theTokenStaysBehindOnceAChainLeavesTheServer() = runTest {
        redirect("http://h/Videos/m1/stream", "http://h/moved/m1")
        redirect("http://h/moved/m1", "https://cdn.example/m1")
        val resolved = redirects.resolve(PlaybackSource.Remote("http://h/Videos/m1/stream", auth))
        assertEquals(PlaybackSource.Remote("https://cdn.example/m1", emptyMap()), resolved)
        assertEquals(2, requestsTo("h").size)
        assertEquals(emptyList(), requestsTo("cdn.example"))
    }

    @Test
    fun anErrorIsLeftToThePlayerToReport() = runTest {
        routes["http://h/Videos/m1/stream"] = { respond("", HttpStatusCode.InternalServerError) }
        val source = PlaybackSource.Remote("http://h/Videos/m1/stream", auth)
        assertEquals(source, redirects.resolve(source))
    }

    @Test
    fun endlessRedirectsFail() = runTest {
        redirect("http://h/a", "/b")
        redirect("http://h/b", "/a")
        assertFailsWith<ApiException.InvalidResponse> { redirects.resolve(PlaybackSource.Remote("http://h/a", auth)) }
    }

    @Test
    fun anUnreachableServerIsANetworkError() = runTest {
        val failing = SameOriginRedirects(MockEngine { throw java.io.IOException("connection refused") })
        assertFailsWith<ApiException.Network> { failing.resolve(PlaybackSource.Remote("http://h/a", auth)) }
    }

    @Test
    fun downloadsSendTheTokenOnlyWithinTheServer() = runTest {
        redirect("http://h/Videos/m1/ms1/Subtitles/3/Stream.srt", "https://cdn.example/m1.srt")
        routes["https://cdn.example/m1.srt"] = { respond("1\n00:00:00,000 --> 00:00:01,000\nHi\n".encodeToByteArray(), HttpStatusCode.OK) }
        val bytes = redirects.download("http://h/Videos/m1/ms1/Subtitles/3/Stream.srt", auth, maxBytes = 1_000)
        assertContentEquals("1\n00:00:00,000 --> 00:00:01,000\nHi\n".encodeToByteArray(), bytes)
        assertEquals("MediaBrowser Token=\"secret\"", requestsTo("h").single().headers[HttpHeaders.Authorization])
        assertNull(requestsTo("cdn.example").single().headers[HttpHeaders.Authorization])
    }

    @Test
    fun aDownloadThatFailsOrIsTooLargeIsNull() = runTest {
        routes["http://h/big.srt"] = { respond(ByteArray(2_000), HttpStatusCode.OK) }
        routes["http://h/missing.srt"] = { respond("", HttpStatusCode.NotFound) }
        assertNull(redirects.download("http://h/big.srt", auth, maxBytes = 1_000))
        assertNull(redirects.download("http://h/missing.srt", auth, maxBytes = 1_000))
    }
}

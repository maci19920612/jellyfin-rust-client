package dev.jellyfinrust.client.testing

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher

/**
 * A MockEngine that routes by path, records requests, and answers 404 for anything unrouted.
 * Pass a test [dispatcher] to run handlers (and their delays) in virtual time.
 */
class MockServer(dispatcher: CoroutineDispatcher? = null) {
    /** Every request so far. Handlers run on several threads (image loads, for one), so appends must not be lost. */
    val requests = java.util.concurrent.CopyOnWriteArrayList<HttpRequestData>()
    private val routes = java.util.concurrent.ConcurrentHashMap<String, suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData>()

    fun on(path: String, handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        routes[path] = handler
    }

    fun json(path: String, body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        on(path) { respond(body, status, headersOf(HttpHeaders.ContentType, "application/json")) }

    val engine = MockEngine(
        MockEngineConfig().apply {
            this.dispatcher = dispatcher
            addHandler { request ->
                requests += request
                val handler = routes[request.url.encodedPath]
                handler?.invoke(this, request) ?: respond("", HttpStatusCode.NotFound)
            }
        },
    )

    fun publicInfo() = json("/System/Info/Public", """{"Id":"srv1","ServerName":"Test","Version":"10.11.0"}""")

    fun auth(status: HttpStatusCode = HttpStatusCode.OK) = if (status == HttpStatusCode.OK) {
        json("/Users/AuthenticateByName", """{"User":{"Id":"u1","Name":"admin"},"AccessToken":"tok","ServerId":"srv1"}""")
    } else {
        on("/Users/AuthenticateByName") { respond("", status) }
    }
}

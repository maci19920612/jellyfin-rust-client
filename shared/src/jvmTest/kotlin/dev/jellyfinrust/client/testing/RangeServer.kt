package dev.jellyfinrust.client.testing

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.IOException

/**
 * Serves [content] like a static file server: honours `Range: bytes=<n>-`, answers `416` past the
 * end, and can misbehave on purpose (ignore ranges, drop the connection, hide the length, send
 * fewer bytes than it announced, or answer an error status).
 */
class RangeServer(var content: ByteArray) {
    /** Answer `200` with the whole body even when a range was asked for. */
    var ignoreRange = false

    /** Fail the body with an IOException once this absolute offset has been sent. */
    var dropAt: Long? = null

    /** Runs before the drop, for example to wait until the client has read everything sent. */
    var beforeDrop: suspend () -> Unit = {}

    /** Leave out Content-Length and Content-Range. */
    var hideLength = false

    /** Announce the full length but end the body cleanly this many bytes early. */
    var shortBy = 0

    /** Answer this status with an empty body instead of the content. */
    var status: HttpStatusCode? = null

    /** Body chunk size, and the pause before each chunk (virtual time in tests that use one). */
    var chunkSize = 16 * 1024
    var chunkDelayMs = 0L

    /** The `Range` header of every request, in order (null when there was none). */
    val ranges = mutableListOf<String?>()
    val requestCount get() = ranges.size

    /** How many bodies are being sent right now, and the most at once. */
    var active = 0
        private set
    var maxActive = 0
        private set

    suspend fun handle(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
        val range = request.headers[HttpHeaders.Range]
        ranges += range
        status?.let { return respond("", it) }
        val size = content.size.toLong()
        val start = range?.takeUnless { ignoreRange }?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
        if (start >= size && range != null && !ignoreRange) {
            return respond("", HttpStatusCode.RequestedRangeNotSatisfiable, headersOf(HttpHeaders.ContentRange, "bytes */$size"))
        }
        val partial = range != null && !ignoreRange
        val headers = buildList {
            if (!hideLength) {
                add(HttpHeaders.ContentLength to listOf((size - start).toString()))
                if (partial) add(HttpHeaders.ContentRange to listOf("bytes $start-${size - 1}/$size"))
            }
            add(HttpHeaders.AcceptRanges to listOf("bytes"))
        }
        val body = ByteChannel()
        // This request's settings, fixed now: a test may change them for the next request.
        val bytes = content
        val end = size - shortBy
        val drop = dropAt
        active++
        maxActive = maxOf(maxActive, active)
        // A fresh job: the writer must outlive the handler, which returns before the body is read.
        CoroutineScope(currentCoroutineContext().minusKey(Job)).launch {
            try {
                var offset = start
                while (offset < end) {
                    if (chunkDelayMs > 0) delay(chunkDelayMs)
                    var next = minOf(offset + chunkSize, end)
                    if (drop != null && drop in offset until next) next = drop
                    body.writeFully(bytes, offset.toInt(), next.toInt())
                    body.flush()
                    offset = next
                    if (drop != null && offset == drop) {
                        beforeDrop()
                        body.close(IOException("connection reset"))
                        return@launch
                    }
                }
                body.flushAndClose()
            } catch (e: Throwable) {
                body.close(e)
                throw e
            } finally {
                active--
            }
        }
        respond(body, if (partial) HttpStatusCode.PartialContent else HttpStatusCode.OK, headersOf(*headers.toTypedArray()))
    }
}

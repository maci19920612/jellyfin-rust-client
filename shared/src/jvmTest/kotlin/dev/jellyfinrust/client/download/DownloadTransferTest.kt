package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.testing.RangeServer
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.headersOf
import io.ktor.http.HttpHeaders
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadTransferTest {
    private val source = Random(42).nextBytes(300_000)
    private val server = RangeServer(source)
    private val http = createHttpClient(MockEngine { server.handle(this, it) })
    private val dir = Path(SystemTemporaryDirectory, "jfr-transfer-${System.nanoTime()}")
    private val part = Path(dir, "media.mkv.part")
    private val headers = mapOf("Authorization" to "MediaBrowser Token=\"tok\"")

    @AfterTest
    fun cleanUp() {
        if (!SystemFileSystem.exists(dir)) return
        SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it) }
        SystemFileSystem.delete(dir)
    }

    private fun readPart(): ByteArray = SystemFileSystem.source(part).buffered().use { it.readByteArray() }

    private fun prewrite(bytes: ByteArray) {
        SystemFileSystem.createDirectories(dir)
        SystemFileSystem.sink(part).buffered().use { it.write(bytes) }
    }

    private suspend fun run(transfer: DownloadTransfer = DownloadTransfer(http), expected: Long? = source.size.toLong()): Long =
        transfer.run(URL, headers, part, expected) {}

    @Test
    fun freshDownload() = runTest {
        val progress = mutableListOf<Long>()
        val total = DownloadTransfer(http).run(URL, headers, part, source.size.toLong()) { progress += it }

        assertEquals(source.size.toLong(), total)
        assertContentEquals(source, readPart())
        assertEquals(listOf<String?>(null), server.ranges)
        assertEquals(source.size.toLong(), progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun resumesWithRange() = runTest {
        val done = source.size * 4 / 10
        prewrite(source.copyOf(done))

        val total = run()

        assertEquals(source.size.toLong(), total)
        assertEquals(listOf<String?>("bytes=$done-"), server.ranges)
        assertContentEquals(source, readPart())
    }

    @Test
    fun onTotalSaysHowMuchOfThePartIsKept() = runTest {
        val seen = mutableListOf<Pair<Long, Long>>()
        prewrite(source.copyOf(100_000))
        DownloadTransfer(http).run(URL, headers, part, source.size.toLong(), onTotal = { t, kept -> seen += t to kept }) {}

        prewrite(source.copyOf(100_000))
        server.ignoreRange = true // a 200 with the whole file: the part is written again from its start
        DownloadTransfer(http).run(URL, headers, part, source.size.toLong(), onTotal = { t, kept -> seen += t to kept }) {}

        val size = source.size.toLong()
        assertEquals(listOf(size to 100_000L, size to 0L), seen)
    }

    @Test
    fun aWholeFileAnsweredAs206IsNotABadResume() = runTest {
        // No part, so no Range asked; a proxy still answers 206 with all of a file bigger than the metadata says.
        val client = createHttpClient(
            MockEngine {
                respond(
                    source, HttpStatusCode.PartialContent,
                    headersOf(
                        HttpHeaders.ContentRange to listOf("bytes 0-${source.size - 1}/${source.size}"),
                        HttpHeaders.ContentLength to listOf(source.size.toString()),
                    ),
                )
            },
        )

        assertEquals(source.size.toLong(), DownloadTransfer(client).run(URL, headers, part, 1_000L) {})

        assertContentEquals(source, readPart())
    }

    @Test
    fun serverIgnoresRangeRestarts() = runTest {
        prewrite(source.copyOf(100_000))
        server.ignoreRange = true

        run()

        assertEquals(listOf<String?>("bytes=100000-"), server.ranges)
        assertContentEquals(source, readPart())
    }

    @Test
    fun droppedConnectionThrowsAndKeepsPart() = runTest {
        val half = source.size / 2L
        val allRead = CompletableDeferred<Unit>()
        server.dropAt = half
        server.beforeDrop = { allRead.await() } // a reset discards unread bytes; drop once the client has them

        assertFailsWith<TransferException.Network> {
            DownloadTransfer(http).run(URL, headers, part, source.size.toLong()) { if (it == half) allRead.complete(Unit) }
        }

        assertContentEquals(source.copyOf(half.toInt()), readPart())
        server.dropAt = null
        run()
        assertEquals("bytes=$half-", server.ranges.last())
        assertContentEquals(source, readPart())
    }

    @Test
    fun cleanCloseBeforeTheEndKeepsThePartToResume() = runTest {
        server.shortBy = 1_000 // a restarting server or a proxy ends the body early, without an error

        assertFailsWith<TransferException.Network> { run() }
        assertContentEquals(source.copyOf(source.size - 1_000), readPart())

        server.shortBy = 0
        run()
        assertEquals("bytes=${source.size - 1_000}-", server.ranges.last())
        assertContentEquals(source, readPart())
    }

    @Test
    fun bodyWithoutALengthIsNotCutToStaleMetadata() = runTest {
        server.hideLength = true

        assertEquals(source.size.toLong(), run(expected = source.size - 1_000L)) // the item's Size is out of date

        assertContentEquals(source, readPart())
    }

    @Test
    fun resumedBodyLongerThanTheFileIsAMismatch() = runTest {
        prewrite(source.copyOf(1_000))
        server.hideLength = true // a 206 without Content-Range: only the size this part started with to go by

        val e = assertFailsWith<TransferException.SizeMismatch> { run(expected = source.size - 1_000L) }

        assertEquals(source.size - 1_000L, e.expected)
    }

    @Test
    fun staleExpectedSizeTrustsTheStream() = runTest {
        // The library wasn't rescanned after the file was replaced: its Size is old, the stream is right.
        assertEquals(source.size.toLong(), run(expected = source.size + 10L))
        assertContentEquals(source, readPart())
    }

    @Test
    fun resumingAPartOfAChangedFileStartsOver() = runTest {
        prewrite(source.copyOf(1_000)) // written when the file was 10 bytes longer

        assertEquals(source.size.toLong(), run(expected = source.size + 10L))

        assertEquals(listOf<String?>("bytes=1000-", null), server.ranges)
        assertContentEquals(source, readPart())
    }

    @Test
    fun reportsTheSizeItSettledOn() = runTest {
        var total: Long? = null
        DownloadTransfer(http).run(URL, headers, part, source.size + 10L, onTotal = { t, _ -> total = t }) {}
        assertEquals(source.size.toLong(), total)
    }

    @Test
    fun completePartWithAStaleExpectedSizeIsComplete() = runTest {
        prewrite(source)

        assertEquals(source.size.toLong(), run(expected = source.size + 10L))

        assertEquals(listOf<String?>("bytes=${source.size}-"), server.ranges)
    }

    @Test
    fun aResumeWithoutAnySizeStartsOverWhole() = runTest {
        prewrite(source.copyOf(1_000))
        server.hideLength = true // a 206 with neither Content-Range nor Content-Length: nothing to check the part against

        assertEquals(source.size.toLong(), run(expected = null))

        assertEquals(listOf<String?>("bytes=1000-", null), server.ranges, "then the whole file, read to its end")
        assertContentEquals(source, readPart())
    }

    @Test
    fun bodyWithoutALengthIsReadToItsEnd() = runTest {
        server.hideLength = true // chunked: a clean end means the server sent it all
        var total: Long? = null

        val size = DownloadTransfer(http).run(URL, headers, part, null, onTotal = { t, _ -> total = t }) {}

        assertEquals(source.size.toLong(), size)
        assertEquals(source.size.toLong(), total)
        assertContentEquals(source, readPart())
    }

    @Test
    fun sizeFromContentLengthWhenNotExpected() = runTest {
        assertEquals(source.size.toLong(), run(expected = null))
        assertContentEquals(source, readPart())
    }

    @Test
    fun sizeFromContentRangeWhenResumingWithoutExpected() = runTest {
        prewrite(source.copyOf(1_000))
        assertEquals(source.size.toLong(), run(expected = null))
        assertContentEquals(source, readPart())
    }

    @Test
    fun rangeNotSatisfiableWhenComplete() = runTest {
        prewrite(source)

        val total = run()

        assertEquals(source.size.toLong(), total)
        assertEquals(listOf<String?>("bytes=${source.size}-"), server.ranges)
        assertContentEquals(source, readPart())
    }

    @Test
    fun partLargerThanTheFileStartsOver() = runTest {
        prewrite(source + ByteArray(1_000)) // left from an earlier, longer version of the file

        assertEquals(source.size.toLong(), run())

        assertEquals(listOf<String?>("bytes=${source.size + 1_000}-", null), server.ranges)
        assertContentEquals(source, readPart())
    }

    @Test
    fun partLargerThanTheFileStartsOverWithoutAnExpectedSize() = runTest {
        prewrite(source + ByteArray(1_000))

        assertEquals(source.size.toLong(), run(expected = null))

        assertContentEquals(source, readPart())
    }

    @Test
    fun aServerThatCantSendTheWholeFileEitherFailsAsATransferError() = runTest {
        prewrite(source.copyOf(1_000))
        server.status = HttpStatusCode.RequestedRangeNotSatisfiable // even for the whole file, after starting over

        val failure = assertFailsWith<Exception> { run() }

        assertIs<TransferException.BadRange>(failure)
        assertEquals(listOf<String?>("bytes=1000-", null), server.ranges)
    }

    @Test
    fun anErrorFromTheCallersCallbacksReachesItAsItIs() = runTest {
        class Stop : Exception() // like the manager's "the session changed": not a network error to retry

        assertFailsWith<Stop> { DownloadTransfer(http).run(URL, headers, part, source.size.toLong(), onTotal = { _, _ -> throw Stop() }) {} }
        assertFailsWith<Stop> { DownloadTransfer(http).run(URL, headers, part, source.size.toLong()) { throw Stop() } }
    }

    @Test
    fun notFound() = runTest {
        server.status = HttpStatusCode.NotFound
        assertFailsWith<TransferException.NotFound> { run() }
    }

    @Test
    fun rejectedToken() = runTest {
        server.status = HttpStatusCode.Unauthorized
        assertFailsWith<TransferException.Unauthorized> { run() }
    }

    @Test
    fun a401FromAnotherHostAfterARedirectSaysNothingAboutTheToken() = runTest {
        // Ktor drops the token on a redirect to another host, so that host's 401 isn't the server rejecting it.
        val client = createHttpClient(
            MockEngine { request ->
                if (request.url.host == "h") {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://cdn.example.com/media.mkv"))
                } else {
                    respond("", HttpStatusCode.Unauthorized)
                }
            },
        )

        val failure = assertFailsWith<TransferException> { run(DownloadTransfer(client)) }

        assertFalse(failure is TransferException.Unauthorized, "the session must not be cleared for it")
        assertEquals(401, assertIs<TransferException.Http>(failure).status)
    }

    @Test
    fun a401AfterARedirectOnTheSameServerIsARejectedToken() = runTest {
        val client = createHttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.startsWith("/Videos")) {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://h/files/media.mkv"))
                } else {
                    respond("", HttpStatusCode.Unauthorized)
                }
            },
        )

        assertFailsWith<TransferException.Unauthorized> { run(DownloadTransfer(client)) }
    }

    @Test
    fun serverError() = runTest {
        server.status = HttpStatusCode.InternalServerError
        assertEquals(500, assertFailsWith<TransferException.Http> { run() }.status)
    }

    @Test
    fun sendsHeaders() = runTest {
        var auth: String? = null
        val client = createHttpClient(MockEngine { auth = it.headers["Authorization"]; server.handle(this, it) })
        run(DownloadTransfer(client))
        assertEquals("MediaBrowser Token=\"tok\"", auth)
    }

    @Test
    fun aRedirectToAnotherHostDoesNotCarryTheToken() = runTest {
        val seen = mutableListOf<io.ktor.client.request.HttpRequestData>()
        val client = createHttpClient(
            MockEngine { request ->
                seen += request
                if (request.url.host == "h") {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://cdn.example.com/media.mkv"))
                } else {
                    server.handle(this, request)
                }
            },
        )

        run(DownloadTransfer(client))

        assertEquals(listOf("h", "cdn.example.com"), seen.map { it.url.host })
        assertNotNull(seen[0].headers[HttpHeaders.Authorization])
        assertNull(seen[1].headers[HttpHeaders.Authorization], "the token stays with the server")
        assertContentEquals(source, readPart())
    }

    @Test
    fun diskWriteError() = runTest {
        // kotlinx-io's FileSystem is sealed, so the transfer takes the sink factory to fake instead.
        val fullDisk: (Path, Boolean) -> RawSink = { _, _ ->
            object : RawSink {
                override fun write(source: Buffer, byteCount: Long) = throw IOException("No space left on device")
                override fun flush() = Unit
                override fun close() = Unit
            }
        }
        assertFailsWith<TransferException.DiskWrite> { run(DownloadTransfer(http, openSink = fullDisk)) }
    }

    @Test
    fun noPartFileWhenTheRequestFails() = runTest {
        server.status = HttpStatusCode.NotFound
        assertFailsWith<TransferException.NotFound> { run() }
        assertNull(SystemFileSystem.metadataOrNull(part))
    }

    private companion object {
        const val URL = "http://h/Videos/m1/stream?static=true"
    }
}

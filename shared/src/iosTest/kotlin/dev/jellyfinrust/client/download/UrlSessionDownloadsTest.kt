package dev.jellyfinrust.client.download

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import platform.Foundation.NSURLSessionConfiguration
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The calls to `URLSession`, against a real server, with a session inside the test process: a background
 * one needs an app, and iOS to suspend it, so that part is to be checked on a device.
 */
class UrlSessionDownloadsTest {
    private val fs = SystemFileSystem
    private val root = Path(SystemTemporaryDirectory, "jfr-url-${Random.nextLong().toULong()}")
    private val part = Path(root, "srv", "u1", "m1", "media.mkv.part")
    private val bytes = Random(3).nextBytes(3_000_000)
    private val headers = mapOf("Authorization" to "MediaBrowser Token=\"tok\"")

    /** The `Range` of every request for the file, and its `Authorization`. */
    private val ranges = MutableStateFlow<List<String?>>(emptyList())
    private val tokens = MutableStateFlow<List<String?>>(emptyList())

    /** The pause before each 64 KiB. */
    private val pauseMs = MutableStateFlow(0L)

    private lateinit var server: EmbeddedServer<*, *>
    private var port = 0

    @BeforeTest
    fun serve() {
        // Not inside runBlocking: there it would be the scope's child, and runBlocking would wait for the server to end.
        server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            routing {
                get("/file") { sendFile(call) }
                get("/gone") { call.respondText("not here", status = HttpStatusCode.NotFound) }
            }
        }
        server.start(wait = false)
        port = runBlocking { server.engine.resolvedConnectors().first().port }
    }

    @AfterTest
    fun cleanUp() {
        server.stop(0, 0)
        deleteTree(root)
    }

    private fun deleteTree(path: Path) {
        val meta = fs.metadataOrNull(path) ?: return
        if (meta.isDirectory) fs.list(path).forEach(::deleteTree)
        fs.delete(path)
    }

    /** With an ETag and ranges, without which iOS keeps nothing of an unfinished download. */
    private suspend fun sendFile(call: ApplicationCall) {
        val range = call.request.header(HttpHeaders.Range)
        ranges.value += range
        tokens.value += call.request.header(HttpHeaders.Authorization)
        val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        call.response.header(HttpHeaders.ETag, "\"v1\"")
        if (range != null) call.response.header(HttpHeaders.ContentRange, "bytes $start-${bytes.size - 1}/${bytes.size}")
        call.respondBytesWriter(
            ContentType.Application.OctetStream,
            if (range != null) HttpStatusCode.PartialContent else HttpStatusCode.OK,
            contentLength = (bytes.size - start).toLong(),
        ) {
            var at = start
            while (at < bytes.size) {
                if (pauseMs.value > 0) delay(pauseMs.value)
                val end = minOf(at + 65_536, bytes.size)
                writeFully(bytes, at, end)
                flush()
                at = end
            }
        }
    }

    private fun transfer() = SystemFileTransfer(UrlSessionDownloads(NSURLSessionConfiguration.ephemeralSessionConfiguration), root)

    private fun read(path: Path) = fs.source(path).buffered().use { it.readByteArray() }

    @Test
    fun aFileIsDownloadedWithItsHeadersAndItsProgress() = runBlocking {
        withTimeout(60_000) {
            pauseMs.value = 10
            var total = 0L
            val progress = mutableListOf<Long>()
            val size = transfer().run("http://127.0.0.1:$port/file", headers, part, null, onTotal = { all, _ -> total = all }) { progress += it }
            assertEquals(bytes.size.toLong(), size)
            assertEquals(size, total)
            assertContentEquals(bytes, read(part))
            assertEquals(listOf<String?>(headers["Authorization"]), tokens.value)
            assertTrue(progress.isNotEmpty() && progress == progress.sorted(), "$progress")
        }
    }

    @Test
    fun aStoppedDownloadGoesOnFromWhereItWas() = runBlocking {
        withTimeout(60_000) {
            pauseMs.value = 50
            val arrived = MutableStateFlow(0L)
            val first = transfer()
            val run = launch(Dispatchers.Default) { first.run("http://127.0.0.1:$port/file", headers, part, null) { arrived.value = it } }
            arrived.first { it > 500_000 }
            run.cancel()
            run.join()
            val kept = first.kept(part)
            assertTrue(kept in 500_000 until bytes.size, "kept $kept")

            pauseMs.value = 0
            assertEquals(bytes.size.toLong(), transfer().run("http://127.0.0.1:$port/file", headers, part, bytes.size.toLong()) {})
            assertContentEquals(bytes, read(part))
            assertEquals(2, ranges.value.size)
            assertEquals(listOf(headers["Authorization"], headers["Authorization"]), tokens.value)
            val from = ranges.value.last()!!.removePrefix("bytes=").substringBefore('-').toLong()
            assertTrue(from >= 500_000, "went on from $from")
        }
    }

    @Test
    fun aRefusalAndAServerThatIsAwayAreFailures() = runBlocking<Unit> {
        withTimeout(60_000) {
            assertFailsWith<TransferException.NotFound> {
                transfer().run("http://127.0.0.1:$port/gone", headers, part, null, onTotal = { _, _ -> fail("no file") }) { fail("no progress") }
            }
            assertFailsWith<TransferException.Network> { transfer().run("http://127.0.0.1:1/file", headers, part, null) {} }
        }
    }

    @Test
    fun aFilePreparedAheadIsThereWhenItsTurnComes() = runBlocking {
        withTimeout(60_000) {
            val transfer = transfer()
            transfer.prepare(listOf(NextFile("http://127.0.0.1:$port/file", headers, part)), null)
            while (!fs.exists(Path(part.parent!!, part.name + ".answer"))) delay(50)
            assertEquals(bytes.size.toLong(), transfer.run("http://127.0.0.1:$port/file", headers, part, null) {})
            assertEquals(1, ranges.value.size)
            assertContentEquals(bytes, read(part))
        }
    }
}

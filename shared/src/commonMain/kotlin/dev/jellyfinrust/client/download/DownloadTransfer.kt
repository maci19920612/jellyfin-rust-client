package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.authorityOf
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.EOFException
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.buffered
import kotlinx.io.files.FileSystem
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** Why a transfer stopped. */
sealed class TransferException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** More bytes than the file has: the part file can't be trusted. */
    class SizeMismatch(val expected: Long, val actual: Long) : TransferException("Expected $expected bytes, got $actual")
    class Http(val status: Int) : TransferException("The server answered $status")
    class NotFound : TransferException("Not found on the server")
    /** The server rejected the session's token. */
    class Unauthorized : TransferException("The server rejected the session")
    /** Even the whole file, asked for again from the start, came back as a part that doesn't fit it. */
    class BadRange : TransferException("The server didn't send the part of the file asked for")
    class DiskWrite(cause: Throwable) : TransferException("Couldn't write the file", cause)
    /** The connection failed, dropped or ended early; the part file keeps what arrived, so a retry resumes. */
    class Network(cause: Throwable) : TransferException("The connection failed", cause)
}

/**
 * Streams one file to a `.part` file through a fixed buffer, never holding the body in memory.
 * An existing part file is resumed with `Range`; a server that ignores the range restarts it, and
 * a part the server can't resume (a `416` for anything but the complete file) is fetched again whole.
 * kotlinx-io's [FileSystem] is sealed, so tests fake the disk through [openSink].
 */
class DownloadTransfer(
    private val http: HttpClient,
    private val fs: FileSystem = SystemFileSystem,
    private val bufferSize: Int = 65_536,
    private val openSink: (Path, append: Boolean) -> RawSink = { path, append -> fs.sink(path, append) },
) : FileTransfer {
    /**
     * Downloads [url] into [part] and returns the file's total size. [onTotal] gets that size, and how
     * many bytes of the part it keeps (the part's size on a resume, 0 when the server sends the file
     * whole), once the server has answered and before any byte is written; for a body without a length,
     * at the end. Keep the total: a resume must be checked against it, not against item metadata that
     * can be stale. [onProgress] gets the bytes on disk after every buffer. Throws [TransferException] on every failure of its own; what the callbacks throw reaches
     * the caller as it is (a session that changed is not a network error to retry).
     */
    override suspend fun run(
        url: String,
        headers: Map<String, String>,
        part: Path,
        expectedBytes: Long?,
        onTotal: suspend (total: Long, kept: Long) -> Unit,
        onProgress: suspend (Long) -> Unit,
    ): Long {
        val existing = kept(part)
        return try {
            attempt(url, headers, part, existing, expectedBytes, onTotal, onProgress)
        } catch (_: StartOver) {
            // The part can't be resumed (larger than the file, or no way to tell it is complete): fetch it whole.
            try {
                fs.delete(part, mustExist = false)
            } catch (e: IOException) {
                throw TransferException.DiskWrite(e)
            }
            try {
                attempt(url, headers, part, 0L, expectedBytes, onTotal, onProgress)
            } catch (_: StartOver) {
                throw TransferException.BadRange() // starting over only once: the server can't send this file
            }
        }
    }

    override suspend fun kept(part: Path): Long = fs.metadataOrNull(part)?.takeIf { it.isRegularFile }?.size ?: 0L

    private suspend fun attempt(
        url: String,
        headers: Map<String, String>,
        part: Path,
        existing: Long,
        expectedBytes: Long?,
        onTotal: suspend (total: Long, kept: Long) -> Unit,
        onProgress: suspend (Long) -> Unit,
    ): Long {
        try {
            return http.prepareGet(url) {
                headers.forEach { (name, value) -> header(name, value) }
                // The size check needs the bytes as stored, not a transparently decompressed body.
                header(HttpHeaders.AcceptEncoding, "identity")
                if (existing > 0) header(HttpHeaders.Range, "bytes=$existing-")
            }.execute { response -> receive(url, response, part, existing, expectedBytes, onTotal, onProgress) }
        } catch (e: TransferException) {
            throw e
        } catch (e: StartOver) {
            throw e
        } catch (e: FromCaller) {
            throw e.error
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive() // really cancelled (pause, sign-out): pass it on
            throw TransferException.Network(e) // the engine gave up on the call
        } catch (e: Exception) {
            throw TransferException.Network(e)
        }
    }

    private suspend fun receive(
        url: String,
        response: HttpResponse,
        part: Path,
        existing: Long,
        expectedBytes: Long?,
        onTotal: suspend (total: Long, kept: Long) -> Unit,
        onProgress: suspend (Long) -> Unit,
    ): Long {
        val range = parseContentRange(response.headers[HttpHeaders.ContentRange])
        val append = when (response.status) {
            HttpStatusCode.OK -> false
            HttpStatusCode.PartialContent -> true
            HttpStatusCode.NotFound -> throw TransferException.NotFound()
            HttpStatusCode.Unauthorized -> {
                // Only the server the token was sent to can reject it: another host a redirect led to never got it.
                if (authorityOf(response.call.request.url) == authorityOf(Url(url))) throw TransferException.Unauthorized()
                throw TransferException.Http(response.status.value)
            }
            HttpStatusCode.RequestedRangeNotSatisfiable -> {
                val total = range?.total ?: expectedBytes // the server's own size first: metadata can be stale
                if (existing > 0 && existing == total) return existing.also { caller { onTotal(it, it) } }
                throw StartOver()
            }
            else -> throw TransferException.Http(response.status.value)
        }
        val start = if (append) existing else 0L
        if (append && range != null && range.start != existing) throw StartOver() // not the range asked for
        val length = response.contentLength()
        val serverTotal = if (append) range?.total ?: length?.plus(existing) else length
        // A part of a file that has changed since (its size with it) is no use: fetch the file whole. A 206 from
        // the start (no part, so no Range asked) is the whole file, which knows its size better than the metadata.
        if (append && start > 0 && expectedBytes != null && serverTotal != null && serverTotal != expectedBytes) throw StartOver()
        // From the start, the stream knows its size better than the item's metadata (a replaced file not yet rescanned).
        // A whole body without a length (chunked) is read to its end: a clean end means the server sent it all,
        // and stale metadata must not cut it short. Only a resumed part needs a size to check against: without
        // one it is fetched again whole, so a retry can succeed instead of failing the same way.
        val total = serverTotal ?: if (append && start > 0) expectedBytes ?: throw StartOver() else null
        if (total != null) caller { onTotal(total, start) }

        val written = writeBody(response, part, append, start, total, onProgress)
        val onDisk = fs.metadataOrNull(part)?.size ?: written
        if (total == null) {
            if (onDisk != written) throw TransferException.SizeMismatch(written, onDisk)
            caller { onTotal(written, written) }
            return written
        }
        // Ended early without an error (a restarting server, a proxy): what arrived is good, so resume later.
        if (written < total) throw TransferException.Network(EOFException("The body ended after $written of $total bytes"))
        if (written != total || onDisk != total) throw TransferException.SizeMismatch(total, if (written != total) written else onDisk)
        return total
    }

    private suspend fun writeBody(
        response: HttpResponse,
        part: Path,
        append: Boolean,
        start: Long,
        total: Long?,
        onProgress: suspend (Long) -> Unit,
    ): Long {
        val sink = try {
            part.parent?.let { fs.createDirectories(it) }
            openSink(part, append).buffered()
        } catch (e: IOException) {
            throw TransferException.DiskWrite(e)
        }
        var written = start
        var failure: Throwable? = null
        try {
            val channel = response.bodyAsChannel()
            val buffer = ByteArray(bufferSize)
            while (true) {
                val n = channel.readAvailable(buffer, 0, buffer.size)
                if (n < 0) break
                if (total != null && written + n > total) throw TransferException.SizeMismatch(total, written + n)
                try {
                    sink.write(buffer, 0, n)
                } catch (e: IOException) {
                    throw TransferException.DiskWrite(e)
                }
                written += n
                caller { onProgress(written) }
            }
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            try {
                sink.close() // flushes what arrived, so a resume continues after it
            } catch (e: IOException) {
                if (failure == null) throw TransferException.DiskWrite(e)
            }
        }
        return written
    }

    /** Runs a callback of the caller's: what it throws is passed on untouched, not taken for a failed connection. */
    private suspend fun caller(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw FromCaller(e)
        }
    }

    private class FromCaller(val error: Exception) : Exception(error)

    /** A part that can't be resumed (a `416` short of complete, a changed file): [run] deletes it and asks for the whole file once. */
    private class StartOver : Exception()

    private class ContentRange(val start: Long, val total: Long?)

    // `bytes 100-999/1000`, or `bytes */1000` on a 416.
    private fun parseContentRange(value: String?): ContentRange? {
        val spec = value?.trim()?.removePrefix("bytes")?.trim() ?: return null
        val total = spec.substringAfter('/', "").trim().toLongOrNull()
        val start = spec.substringBefore('/').substringBefore('-').trim().toLongOrNull() ?: return ContentRange(-1, total)
        return ContentRange(start, total)
    }
}

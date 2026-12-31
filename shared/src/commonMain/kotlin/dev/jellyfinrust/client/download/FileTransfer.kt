package dev.jellyfinrust.client.download

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.io.files.Path

/** Fetches a download's file: in the app ([DownloadTransfer]), or through the system's own downloader ([SystemFileTransfer]). */
interface FileTransfer {
    /**
     * Downloads [url] into [part] and returns the file's total size, going on from what an earlier run
     * left. [onTotal] gets that size, and how many bytes of it are here already, once the server has
     * answered; [onProgress] gets the bytes that are here as they arrive. Cancelling it stops the
     * transfer and keeps what has arrived. Throws [TransferException] on every failure of its own; what
     * the callbacks throw reaches the caller as it is.
     */
    suspend fun run(
        url: String,
        headers: Map<String, String>,
        part: Path,
        expectedBytes: Long?,
        onTotal: suspend (total: Long, kept: Long) -> Unit = { _, _ -> },
        onProgress: suspend (Long) -> Unit,
    ): Long

    /** How many bytes of [part]'s file are here, so that the next [run] doesn't have to fetch them again. */
    suspend fun kept(part: Path): Long

    /** Whether [part]'s file is here as a whole from before its [run], which then needs no server. */
    fun complete(part: Path): Boolean = false

    /**
     * Whether files can be fetched before their [run], so that a queue goes on while the app is suspended
     * and can't start the next one itself. Only then is [prepare] called.
     */
    val runsAhead: Boolean get() = false

    /**
     * The files that come after [running] (the part of the one whose turn it is, which may not have reached
     * its [run] yet), in order. They replace the ones told before: what is being fetched for any other file
     * is stopped, and what has arrived is kept.
     */
    suspend fun prepare(next: List<NextFile>, running: Path?) = Unit

    /** A file that was being fetched ahead of its [run] has failed: [prepare] starts it again. */
    val aheadLost: Flow<Unit> get() = emptyFlow()
}

/** A file that [FileTransfer.run] will be asked for later, with the same arguments. */
class NextFile(val url: String, val headers: Map<String, String>, val part: Path)

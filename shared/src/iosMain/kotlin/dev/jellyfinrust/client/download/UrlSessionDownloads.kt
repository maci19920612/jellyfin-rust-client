@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.jellyfinrust.client.download

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.files.Path
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorBackgroundTaskCancelledReasonKey
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorCannotCreateFile
import platform.Foundation.NSURLErrorCannotWriteToFile
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateCanceling
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.create
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.ENOSPC
import platform.posix.memcpy
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume

/**
 * iOS's own downloader: a `URLSession` whose downloads, with a background [configuration], are run by the
 * system, whether the app is on screen, suspended or gone. It retries a lost connection by itself, and
 * starts the app in the background when its downloads have ended, or gives a suspended one time.
 *
 * A task carries the request's key and the download's name in its description, which iOS keeps with it.
 */
internal class UrlSessionDownloads(
    private val configuration: NSURLSessionConfiguration,
    /** iOS has told everything it started the app, or woke it up, for. */
    private val onEventsTold: () -> Unit = {},
) : SystemDownloads {
    @Volatile
    override var listener: SystemDownloadListener? = null

    /**
     * Made at the first use, when [listener] is set: from then on iOS tells what happened while the app was
     * away. Its delegate is called on a queue of its own, one call at a time.
     */
    private val session: NSURLSession by lazy { NSURLSession.sessionWithConfiguration(configuration, delegate = Delegate(), delegateQueue = null) }

    private val lock = NSLock()

    /** The bytes that are here by task, those from before a resume included. */
    private val written = mutableMapOf<ULong, Long>()

    /** The tasks whose end the delegate has heard of. */
    private val ended = mutableSetOf<ULong>()

    override suspend fun running(): List<SystemDownload> = tasks().mapNotNull { task ->
        val (key, name) = task.label() ?: return@mapNotNull null
        SystemDownload(name, key, bytesOf(task))
    }

    private suspend fun tasks(): List<NSURLSessionDownloadTask> = suspendCancellableCoroutine { answer ->
        session.getAllTasksWithCompletionHandler { all ->
            // One that is being cancelled is as good as gone. One that has ended counts until the delegate has heard so: what
            // became of it is still to come, and it must not be started a second time meanwhile.
            val gone = locked { ended.toSet() }
            answer.resume(
                all.orEmpty().filterIsInstance<NSURLSessionDownloadTask>()
                    .filter { it.state != NSURLSessionTaskStateCanceling && it.taskIdentifier !in gone },
            )
        }
    }

    override fun start(name: String, key: String, url: String, headers: Map<String, String>, resumeData: ByteArray?) {
        val task = if (resumeData != null) {
            session.downloadTaskWithResumeData(resumeData.toNSData())
        } else {
            val request = NSMutableURLRequest(uRL = NSURL(string = url))
            headers.forEach { (field, value) -> request.setValue(value, forHTTPHeaderField = field) }
            // The size check needs the bytes as stored, not a transparently decompressed body.
            request.setValue("identity", forHTTPHeaderField = "Accept-Encoding")
            session.downloadTaskWithRequest(request)
        }
        task.taskDescription = "$key $name"
        task.resume()
    }

    override suspend fun stop(name: String): SystemResumeData? {
        var kept: SystemResumeData? = null
        for (task in tasks()) {
            if (task.label()?.second != name) continue
            val bytes = bytesOf(task) // before its end, with which they are forgotten
            val data = withTimeoutOrNull(STOP_MS) {
                suspendCancellableCoroutine { answer -> task.cancelByProducingResumeData { if (answer.isActive) answer.resume(it) } }
            }
            if (data != null) kept = SystemResumeData(bytes, data.toByteArray())
        }
        return kept
    }

    private fun NSURLSessionTask.label(): Pair<String, String>? =
        taskDescription?.takeIf { ' ' in it }?.let { it.substringBefore(' ') to it.substringAfter(' ') }

    private fun bytesOf(task: NSURLSessionTask): Long = locked { written[task.taskIdentifier] } ?: task.countOfBytesReceived

    private fun progress(task: NSURLSessionTask, bytes: Long, total: Long) {
        val status = (task.response as? NSHTTPURLResponse)?.statusCode?.toInt()
        if (status != null && status != 200 && status != 206) return // the page that says no is not the file
        locked { written[task.taskIdentifier] = bytes }
        val (_, name) = task.label() ?: return
        listener?.progress(name, bytes, total.takeIf { it > 0 })
    }

    private inline fun <R> locked(block: () -> R): R {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    private inner class Delegate : NSObject(), NSURLSessionDownloadDelegateProtocol {
        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didWriteData: Long,
            totalBytesWritten: Long,
            totalBytesExpectedToWrite: Long,
        ) = progress(downloadTask, totalBytesWritten, totalBytesExpectedToWrite)

        override fun URLSession(session: NSURLSession, downloadTask: NSURLSessionDownloadTask, didResumeAtOffset: Long, expectedTotalBytes: Long) =
            progress(downloadTask, didResumeAtOffset, expectedTotalBytes)

        /** The body has arrived, whatever the server's status. iOS deletes the file when this returns. */
        override fun URLSession(session: NSURLSession, downloadTask: NSURLSessionDownloadTask, didFinishDownloadingToURL: NSURL) {
            val (key, name) = downloadTask.label() ?: return
            val path = didFinishDownloadingToURL.path ?: return
            val response = downloadTask.response as? NSHTTPURLResponse
            val status = response?.statusCode?.toInt() ?: 0
            val total = when {
                response == null -> null
                status == 206 -> contentRangeTotal(response.valueForHTTPHeaderField("Content-Range"))
                else -> response.expectedContentLength.takeIf { it >= 0 }
            }
            listener?.finished(name, key, Path(path), SystemAnswer(status, total, response?.URL?.absoluteString, response?.MIMEType))
        }

        /** The end of every task: without an error the file has been told of already. */
        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            didCompleteWithError?.let { failed(task, it) }
            locked {
                written.remove(task.taskIdentifier)
                ended += task.taskIdentifier
            }
        }

        private fun failed(task: NSURLSessionTask, error: NSError) {
            // Cancelled without a reason of iOS's (the user closed the app, or doesn't let it work in the background): [stop] did it.
            if (error.domain == NSURLErrorDomain && error.code == NSURLErrorCancelled && error.userInfo[NSURLErrorBackgroundTaskCancelledReasonKey] == null) return
            val (key, name) = task.label() ?: return
            val data = error.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData
            listener?.failed(name, key, error.localizedDescription, error.isNoSpace(), data?.let { SystemResumeData(bytesOf(task), it.toByteArray()) })
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) = onEventsTold()
    }

    private fun NSError.isNoSpace(): Boolean =
        (domain == NSURLErrorDomain && (code == NSURLErrorCannotWriteToFile || code == NSURLErrorCannotCreateFile)) ||
            (domain == NSPOSIXErrorDomain && code == ENOSPC.toLong()) ||
            (userInfo[NSUnderlyingErrorKey] as? NSError)?.isNoSpace() == true

    companion object {
        /** Longer than iOS takes to say what is needed to go on, if it says so at all. */
        private const val STOP_MS = 5_000L

        /**
         * For the app: one connection to the server at a time, so files usually arrive in the order they were asked for. (Not over
         * HTTP/2, where one connection carries several: they then share the bandwidth.)
         */
        fun backgroundConfiguration(): NSURLSessionConfiguration =
            NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier("dev.jellyfinrust.client.downloads").apply {
                HTTPMaximumConnectionsPerHost = 1
            }
    }
}

private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

private fun NSData.toByteArray(): ByteArray {
    val bytes = ByteArray(length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    return bytes
}

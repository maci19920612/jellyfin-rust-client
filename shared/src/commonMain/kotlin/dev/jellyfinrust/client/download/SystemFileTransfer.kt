package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.authorityOf
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.EOFException
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.FileSystem
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64

/**
 * A downloader of the system's own that goes on while the app is suspended or gone, and tells the app
 * what happened when it runs again (iOS's background `URLSession`). A download is known by a name the
 * app gives it; the system keeps the name, and the request's key, with it.
 */
interface SystemDownloads {
    /** Told of every download, on a thread of the system's, in order. Set before anything else is called. */
    var listener: SystemDownloadListener?

    /** The downloads under way, also those that an earlier run of the app started. */
    suspend fun running(): List<SystemDownload>

    /** Starts a download, or goes on with one that [resumeData] was kept of (its request is then the one it began with). */
    fun start(name: String, key: String, url: String, headers: Map<String, String>, resumeData: ByteArray?)

    /** Stops the downloads called [name] without telling the listener. The answer is what is needed to go on, or null. */
    suspend fun stop(name: String): SystemResumeData?
}

class SystemDownload(val name: String, val key: String, val bytes: Long)

class SystemResumeData(val bytes: Long, val data: ByteArray)

/** What the server answered to a finished download, whatever its status. */
@Serializable
data class SystemAnswer(
    val status: Int,
    /** The size the answer says the whole file has, or null. */
    val total: Long?,
    /** The address that answered, after redirects. */
    val url: String?,
    /** The `Content-Type`, or null. */
    val type: String? = null,
) {
    /** Whether the body is the file asked for: not a refusal, nor the page of a login or a proxy that answers for the server. */
    val isFile: Boolean get() = (status == 200 || status == 206) && type?.startsWith("text/html", ignoreCase = true) != true
}

interface SystemDownloadListener {
    fun progress(name: String, bytes: Long, total: Long?)

    /** [file] is only there until this returns. */
    fun finished(name: String, key: String, file: Path, answer: SystemAnswer)

    /** [noSpace] when the file couldn't be written, else the connection failed or the system gave up. */
    fun failed(name: String, key: String, reason: String, noSpace: Boolean, resume: SystemResumeData?)
}

/**
 * Fetches files through [SystemDownloads]. The system may finish or fail a download while no [run] waits
 * for it, in this run of the app or before it: what came of it is kept in files beside the part, where the
 * next [run] finds it. The part itself is only there once it is whole:
 *
 * - `<part>.body` and `<part>.answer`: a finished download, not looked at yet.
 * - `<part>.resume`: what the system needs to go on with an unfinished one.
 * - `<part>.resumed`: the same, while the system goes on with it: until it says so, that much is here.
 *
 * One [run] at a time, as [DownloadManager]'s queue has it.
 */
class SystemFileTransfer(
    private val system: SystemDownloads,
    /** Names are the parts' paths in here: the folder itself can move between two runs of the app. */
    private val root: Path,
    private val fs: FileSystem = SystemFileSystem,
    /**
     * Whether downloads may be stopped and started again to have them in the queue's order. The system puts off
     * what an app starts in the background, so not there: they had better go on as they are.
     */
    private val mayReorder: () -> Boolean = { true },
) : FileTransfer, SystemDownloadListener {
    private sealed interface End {
        data object Finished : End
        class Failed(val reason: String, val noSpace: Boolean) : End
    }

    private class Progress(val bytes: Long, val total: Long?)

    private class Waiter(val name: String) {
        val progress = MutableStateFlow<Progress?>(null)
        val ended = CompletableDeferred<End>()
    }

    @Serializable
    private class Answer(val key: String, val answer: SystemAnswer)

    @Serializable
    private class Resume(val key: String, val bytes: Long, val data: String)

    /** The running [run]'s. Set before it looks for anything, so that nothing falls between looking and waiting. */
    @Volatile
    private var waiter: Waiter? = null

    /** Held while downloads are started and stopped. */
    private val lock = Mutex()

    /** Held for the moment a finished download is put beside its part, or what is there is cleared for a new start: see [exclusively]. */
    private val files = Mutex()

    /** What [prepare] was last told, in order. Touched under [lock]. */
    private var ahead = emptyList<NextFile>()

    private val systemHasIt = MutableStateFlow(false)

    /** Whether a [run] only waits for the system: the app has nothing to do then, and may be suspended. */
    val waiting: StateFlow<Boolean> = systemHasIt.asStateFlow()

    override val runsAhead: Boolean get() = true

    private val lost = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val aheadLost: Flow<Unit> = lost.asSharedFlow()

    init {
        system.listener = this
    }

    /** Also what the system has fetched so far, or in full, before the file's turn: it takes its room already. */
    override suspend fun kept(part: Path): Long {
        val whole = maxOf(sizeOf(part), if (complete(part)) sizeOf(bodyFile(part)) else 0L)
        if (whole > 0) return whole
        val name = nameOf(part)
        val live = waiter?.takeIf { it.name == name }?.progress?.value?.bytes
            ?: system.running().filter { it.name == name }.maxOfOrNull { it.bytes }
        return maxOf(live ?: 0L, read(resumeFile(part), Resume.serializer())?.bytes ?: 0L, read(resumedFile(part), Resume.serializer())?.bytes ?: 0L)
    }

    /** A refusal from before the file's turn doesn't count, and is asked for again: the server may have been restarting. */
    override fun complete(part: Path): Boolean = read(answerFile(part), Answer.serializer())?.answer?.isFile == true && fs.exists(bodyFile(part))

    override suspend fun run(
        url: String,
        headers: Map<String, String>,
        part: Path,
        expectedBytes: Long?,
        onTotal: suspend (total: Long, kept: Long) -> Unit,
        onProgress: suspend (Long) -> Unit,
    ): Long {
        // Whole already: the app ended before it could give the file its name.
        val whole = sizeOf(part)
        if (whole > 0 && whole == expectedBytes) {
            onTotal(whole, whole)
            return whole
        }
        val name = nameOf(part)
        val key = requestKey(url, headers)
        val mine = Waiter(name)
        waiter = mine
        try {
            begin(mine, key, url, headers, part)
            val end = coroutineScope {
                val reporter = launch {
                    var told = false
                    mine.progress.filterNotNull().collect { now ->
                        if (!told && now.total != null) {
                            told = true
                            onTotal(now.total, now.bytes)
                        }
                        onProgress(now.bytes)
                    }
                }
                mine.ended.await().also { reporter.cancel() }
            }
            systemHasIt.value = false
            return when (end) {
                is End.Finished -> settle(url, part, onTotal)
                is End.Failed -> {
                    val cause = IOException(end.reason)
                    throw if (end.noSpace) TransferException.DiskWrite(cause) else TransferException.Network(cause)
                }
            }
        } finally {
            systemHasIt.value = false
            waiter = null
            // Stopped (a pause, a delete, no room), or an earlier download of the same file came in first.
            withContext(NonCancellable) { lock.withLock { stop(part) } }
        }
    }

    /** Finds what there is of the file, finished or under way, or starts it. */
    private suspend fun begin(mine: Waiter, key: String, url: String, headers: Map<String, String>, part: Path) = lock.withLock {
        if (complete(part)) {
            mine.ended.complete(End.Finished)
            return@withLock
        }
        val running = system.running().filter { it.name == mine.name }
        if (mine.ended.isCompleted) return@withLock // it ended just now
        if (running.none { it.key == key }) {
            if (running.isNotEmpty()) stop(part)
            // It was paused, or failed, while later files went on: its turn is now, and the system would leave it for last.
            val behind = if (mayReorder()) stopAll(ahead) else emptyList()
            if (!start(key, url, headers, part)) mine.ended.complete(End.Finished) // it came in this moment
            behind.forEach(::start)
        }
        systemHasIt.value = !mine.ended.isCompleted
    }

    override suspend fun prepare(next: List<NextFile>, running: Path?) = lock.withLock {
        ahead = next
        val wanted = next.associateBy { nameOf(it.part) }
        val turn = running?.let(::nameOf)
        val underWay = system.running().groupBy { it.name }
        for (name in underWay.keys) {
            if (name !in wanted && name != turn && name != waiter?.name) stop(Path(root, name))
        }
        next.forEachIndexed { place, file ->
            val name = nameOf(file.part)
            if (name == waiter?.name) return@forEachIndexed // its turn has come meanwhile
            val key = requestKey(file.url, file.headers)
            if (sizeOf(file.part) > 0 || complete(file.part)) {
                if (name in underWay) stop(file.part) // started a second time while its end was still to be told
                return@forEachIndexed
            }
            if (underWay[name]?.any { it.key == key } == true) return@forEachIndexed
            if (name in underWay) stop(file.part)
            // Those behind it start again after it: the system takes them in the order they were started, as a rule.
            val behind = if (mayReorder()) stopAll(next.drop(place + 1)) else emptyList()
            start(file)
            behind.forEach(::start)
        }
    }

    /** Call under the lock. Stops those of [files] that are under way, and answers which. */
    private suspend fun stopAll(files: List<NextFile>): List<NextFile> {
        val names = system.running().map { it.name }.toSet()
        return files.filter { nameOf(it.part) in names && nameOf(it.part) != waiter?.name }.onEach { stop(it.part) }
    }

    /** Call under the lock. */
    private fun start(file: NextFile) = start(requestKey(file.url, file.headers), file.url, file.headers, file.part)

    /** Call under the lock. False when there is nothing to start, as the file has come in meanwhile. */
    private fun start(key: String, url: String, headers: Map<String, String>, part: Path): Boolean {
        val data = exclusively {
            if (complete(part)) return false
            // The system repeats the first request to go on, with its address and its token: no use for another one.
            val resume = read(resumeFile(part), Resume.serializer())?.takeIf { it.key == key }
            fs.createDirectories(part.parent!!)
            forget(part)
            fs.delete(part, mustExist = false) // the start of a file, from a transfer inside the app: the system can't go on from it
            resume?.let {
                write(resumedFile(part), Resume.serializer(), it)
                Base64.decode(it.data)
            }
        }
        system.start(nameOf(part), key, url, headers, data)
        return true
    }

    /**
     * Runs [block] while the system's thread, or the app's, doesn't touch the same files. Not a suspending lock, as the
     * system has to be answered at once; it is held for a few calls to the file system only, so waiting is trying again.
     */
    private inline fun <T> exclusively(block: () -> T): T {
        while (!files.tryLock()) Unit
        try {
            return block()
        } finally {
            files.unlock()
        }
    }

    /** Call under the lock. Stops what the system does for [part] and keeps what has arrived. */
    private suspend fun stop(part: Path) {
        val name = nameOf(part)
        val key = system.running().firstOrNull { it.name == name }?.key ?: return
        val resume = system.stop(name)
        // Stopped before it had gone on: what it was started with is still the best there is. If the system can't use it a
        // second time, that download fails, and the next one starts over.
        if (resume == null && fs.exists(resumedFile(part))) fs.atomicMove(resumedFile(part), resumeFile(part)) else keep(part, key, resume)
    }

    private fun keep(part: Path, key: String, resume: SystemResumeData?) {
        val before = read(resumedFile(part), Resume.serializer())?.bytes ?: 0L
        fs.delete(resumedFile(part), mustExist = false)
        if (resume == null || part.parent?.let(fs::exists) != true) return // nothing to go on from, or the download is deleted
        write(resumeFile(part), Resume.serializer(), Resume(key, maxOf(before, resume.bytes), Base64.encode(resume.data)))
    }

    /** Looks at a finished download, and makes it the part if it is the file. */
    private suspend fun settle(url: String, part: Path, onTotal: suspend (total: Long, kept: Long) -> Unit): Long {
        val body = bodyFile(part)
        val answer = read(answerFile(part), Answer.serializer())?.answer
        if (answer == null || !fs.exists(body)) {
            forget(part)
            throw TransferException.DiskWrite(IOException("The downloaded file couldn't be kept"))
        }
        val size = sizeOf(body)
        val failure = when {
            answer.isFile -> when {
                answer.total == null || size == answer.total -> null
                size < answer.total -> TransferException.Network(EOFException("The body ended after $size of ${answer.total} bytes"))
                else -> TransferException.SizeMismatch(answer.total, size)
            }
            answer.status == 404 -> TransferException.NotFound()
            // Whether the system's own repeated request carries the token is not promised: asked again from the start, it does.
            answer.status == 401 && fs.exists(resumedFile(part)) -> TransferException.Network(IOException("Refused to go on with the download"))
            // Only the server the token was sent to can reject it, not another one that a redirect led to.
            answer.status == 401 && (answer.url == null || authorityOf(Url(answer.url)) == authorityOf(Url(url))) -> TransferException.Unauthorized()
            else -> TransferException.Http(answer.status)
        }
        if (failure != null) {
            forget(part)
            throw failure
        }
        onTotal(size, size) // may throw, and then finds the file again next time
        try {
            fs.delete(part, mustExist = false)
            fs.atomicMove(body, part)
        } catch (e: IOException) {
            throw TransferException.DiskWrite(e)
        }
        forget(part)
        return size
    }

    private fun forget(part: Path) {
        for (file in listOf(answerFile(part), bodyFile(part), resumeFile(part), resumedFile(part))) fs.delete(file, mustExist = false)
    }

    // --- What the system tells, on its thread ---------------------------------------------------

    override fun progress(name: String, bytes: Long, total: Long?) {
        waiter?.takeIf { it.name == name }?.progress?.value = Progress(bytes, total)
    }

    override fun finished(name: String, key: String, file: Path, answer: SystemAnswer) {
        val part = Path(root, name)
        try {
            // Without its folder the download has been deleted, and the file goes the same way.
            if (part.parent?.let(fs::exists) == true) {
                exclusively {
                    fs.delete(answerFile(part), mustExist = false)
                    fs.delete(bodyFile(part), mustExist = false)
                    fs.atomicMove(file, bodyFile(part))
                    write(answerFile(part), Answer.serializer(), Answer(key, answer)) // last: with it the body is known to be whole
                }
            }
        } catch (e: IOException) {
            println("Couldn't keep the downloaded file $name: $e")
        }
        end(name, End.Finished)
        if (answer.status in 502..504 && waiter?.name != name) lost.tryEmit(Unit) // a proxy whose server is away for a moment
    }

    override fun failed(name: String, key: String, reason: String, noSpace: Boolean, resume: SystemResumeData?) {
        println("The system's download of $name failed: $reason")
        val part = Path(root, name)
        // The system also says that it can't write when the start of a file it should go on from is gone: that is worth another try.
        val full = noSpace && !fs.exists(resumedFile(part))
        try {
            keep(part, key, resume)
        } catch (e: IOException) {
            println("Couldn't keep what there is of $name: $e")
        }
        end(name, End.Failed(reason, full))
        if (waiter?.name != name) lost.tryEmit(Unit)
    }

    private fun end(name: String, end: End) {
        val mine = waiter?.takeIf { it.name == name } ?: return
        systemHasIt.value = false // first: the app has something to do from here on
        mine.ended.complete(end)
    }

    // --- Files ----------------------------------------------------------------------------------

    private fun nameOf(part: Path): String = part.toString().removePrefix(root.toString()).trimStart('/')

    private fun bodyFile(part: Path) = Path(part.parent!!, part.name + ".body")
    private fun answerFile(part: Path) = Path(part.parent!!, part.name + ".answer")
    private fun resumeFile(part: Path) = Path(part.parent!!, part.name + ".resume")
    private fun resumedFile(part: Path) = Path(part.parent!!, part.name + ".resumed")

    private fun sizeOf(path: Path): Long = fs.metadataOrNull(path)?.takeIf { it.isRegularFile }?.size ?: 0L

    private fun <T> read(file: Path, serializer: KSerializer<T>): T? {
        if (!fs.exists(file)) return null
        return try {
            ApiJson.decodeFromString(serializer, fs.source(file).buffered().use { it.readString() })
        } catch (e: Exception) {
            null // cut off while it was written: as good as not there
        }
    }

    private fun <T> write(file: Path, serializer: KSerializer<T>, value: T) =
        fs.sink(file).buffered().use { it.writeString(ApiJson.encodeToString(serializer, value)) }
}

/** The whole file's size in a `Content-Range` header (`bytes 100-999/1000`), or null. */
internal fun contentRangeTotal(value: String?): Long? = value?.substringAfter('/', "")?.trim()?.toLongOrNull()

/**
 * Tells one request from another without holding its token: a 64-bit FNV-1a hash of the address and the
 * token. The rest of the header (the device's name, the app's version) may change without the server
 * minding, and a download goes on over an update of the app.
 */
internal fun requestKey(url: String, headers: Map<String, String>): String {
    var hash = 0xcbf29ce484222325uL
    val text = url + "\n" + headers[HttpHeaders.Authorization].orEmpty().substringAfter("Token=")
    for (byte in text.encodeToByteArray()) hash = (hash xor byte.toUByte().toULong()) * 0x100000001b3uL
    return hash.toString(16)
}

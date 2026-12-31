package dev.jellyfinrust.client.download

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SystemFileTransferTest {
    private val fs = SystemFileSystem
    private val root = Path(SystemTemporaryDirectory, "jfr-sys-${Random.nextLong().toULong()}")
    private val part = Path(root, "srv", "u1", "m1", "media.mkv.part")
    private val name = "srv/u1/m1/media.mkv.part"
    private val bytes = Random(1).nextBytes(5_000)
    private val url = "http://h/Videos/m1/stream"
    private val headers = auth("tok")

    private fun auth(token: String) = mapOf("Authorization" to "MediaBrowser Device=\"d\", Token=\"$token\"")

    @AfterTest
    fun cleanUp() = deleteTree(root)

    private fun deleteTree(path: Path) {
        val meta = fs.metadataOrNull(path) ?: return
        if (meta.isDirectory) fs.list(path).forEach(::deleteTree)
        fs.delete(path)
    }

    private fun read(path: Path) = fs.source(path).buffered().use { it.readByteArray() }

    /** The system: its downloads outlive the transfer that started them, as they outlive the app. */
    private inner class FakeSystem : SystemDownloads {
        inner class Task(val name: String, val key: String, val url: String, val headers: Map<String, String>, val resumedWith: ByteArray?) {
            var bytes = 0L
        }

        override var listener: SystemDownloadListener? = null
        val tasks = mutableListOf<Task>()
        val started = mutableListOf<Task>()

        /** Runs while the next stop is on its way. */
        var duringStop: () -> Unit = {}

        /** Runs while the next look at the running downloads is on its way. */
        var duringRunning: () -> Unit = {}

        /** What a stop answers for a task that has bytes. */
        var resumable = true

        override suspend fun running(): List<SystemDownload> {
            val seen = tasks.map { SystemDownload(it.name, it.key, it.bytes) }
            duringRunning.also { duringRunning = {} }()
            return seen
        }

        override fun start(name: String, key: String, url: String, headers: Map<String, String>, resumeData: ByteArray?) {
            Task(name, key, url, headers, resumeData).also { tasks += it; started += it }
        }

        override suspend fun stop(name: String): SystemResumeData? {
            duringStop.also { duringStop = {} }()
            val stopped = tasks.filter { it.name == name }
            tasks -= stopped.toSet()
            return stopped.lastOrNull()?.takeIf { it.bytes > 0 && resumable }?.let { SystemResumeData(it.bytes, "go on from ${it.bytes}".encodeToByteArray()) }
        }

        fun progress(task: Task, now: Long, total: Long? = bytes.size.toLong()) {
            task.bytes = now
            listener!!.progress(task.name, now, total)
        }

        fun finish(task: Task, body: ByteArray = bytes, status: Int = 200, total: Long? = body.size.toLong(), answeredBy: String? = task.url) {
            tasks -= task
            val temp = Path(root, "system-temp")
            fs.createDirectories(root)
            fs.sink(temp).buffered().use { it.write(body) }
            listener!!.finished(task.name, task.key, temp, SystemAnswer(status, total, answeredBy))
            if (fs.exists(temp)) fs.delete(temp) // as the system does
        }

        fun fail(task: Task, noSpace: Boolean = false, resume: SystemResumeData? = null) {
            tasks -= task
            listener!!.failed(task.name, task.key, "lost", noSpace, resume)
        }
    }

    private val system = FakeSystem()
    private val transfer = SystemFileTransfer(system, root)

    private suspend fun SystemFileTransfer.fetch(expected: Long? = null, headers: Map<String, String> = this@SystemFileTransferTest.headers, onProgress: suspend (Long) -> Unit = {}) =
        run(url, headers, part, expected, onProgress = onProgress)

    private fun besides(): List<String> = fs.list(part.parent!!).map { it.name }.sorted()

    @Test
    fun aFinishedDownloadBecomesThePartAndLeavesNothingElse() = runTest {
        val totals = mutableListOf<Pair<Long, Long>>()
        val progress = mutableListOf<Long>()
        val run = async { transfer.run(url, headers, part, null, onTotal = { total, kept -> totals += total to kept }) { progress += it } }
        runCurrent()
        val task = system.tasks.single()
        assertEquals(listOf(name, url), listOf(task.name, task.url))
        assertEquals(headers, task.headers)
        assertNull(task.resumedWith)
        assertTrue(transfer.waiting.value)
        system.progress(task, 1_000)
        runCurrent()
        system.progress(task, 2_000)
        runCurrent()
        assertEquals(2_000, transfer.kept(part))
        system.finish(task)
        assertFalse(transfer.waiting.value) // at once: the app has work now
        assertEquals(5_000, run.await())
        assertContentEquals(bytes, read(part))
        assertEquals(listOf("media.mkv.part"), besides())
        assertEquals(listOf(1_000L, 2_000L), progress)
        assertEquals(listOf(5_000L to 1_000L, 5_000L to 5_000L), totals)
        assertEquals(5_000, transfer.kept(part))
    }

    @Test
    fun stoppedItKeepsWhatIsNeededToGoOnAndTheNextRunUsesIt() = runTest {
        val run = launch { transfer.fetch() }
        runCurrent()
        system.progress(system.tasks.single(), 3_000)
        run.cancelAndJoin()
        assertTrue(system.tasks.isEmpty())
        assertFalse(transfer.waiting.value)
        assertEquals(3_000, transfer.kept(part))

        // The app started again.
        val again = SystemFileTransfer(system, root)
        assertEquals(3_000, again.kept(part))
        val second = async { again.fetch() }
        runCurrent()
        val task = system.tasks.single()
        assertEquals("go on from 3000", task.resumedWith?.decodeToString())
        system.finish(task, status = 206)
        assertEquals(5_000, second.await())
        assertContentEquals(bytes, read(part))
        assertEquals(listOf("media.mkv.part"), besides())
    }

    @Test
    fun whatIsHereCountsBeforeAResumedDownloadHasGoneOnAndSurvivesAnotherStop() = runTest {
        val run = launch { transfer.fetch() }
        runCurrent()
        system.progress(system.tasks.single(), 3_000)
        run.cancelAndJoin()

        val second = launch { transfer.fetch() }
        runCurrent()
        assertEquals(3_000, transfer.kept(part)) // the task has said nothing yet
        second.cancelAndJoin() // and has nothing to answer
        assertEquals(3_000, transfer.kept(part))

        val third = async { transfer.fetch() }
        runCurrent()
        assertEquals("go on from 3000", system.tasks.single().resumedWith?.decodeToString())
        system.finish(system.tasks.single(), status = 206)
        assertEquals(5_000, third.await())
        assertEquals(listOf("media.mkv.part"), besides())
    }

    @Test
    fun whatTheSystemCantGoOnFromIsNotTriedForEver() = runTest {
        val run = launch { transfer.fetch() }
        runCurrent()
        system.progress(system.tasks.single(), 3_000)
        run.cancelAndJoin()
        val again = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        system.fail(system.tasks.single(), noSpace = true) // how iOS says that its own file is gone
        assertTrue(again.await().exceptionOrNull() is TransferException.Network) // worth a retry
        assertEquals(0, transfer.kept(part))
        val fresh = launch { transfer.fetch() }
        runCurrent()
        assertNull(system.tasks.single().resumedWith)
        fresh.cancelAndJoin()
    }

    @Test
    fun onlyAFailureThatNobodyWaitsForIsToldAsLost() = runTest {
        var lost = 0
        backgroundScope.launch { transfer.aheadLost.collect { lost++ } }
        val run = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        transfer.prepare(listOf(next("m2")), null)
        system.fail(system.tasks[1])
        runCurrent()
        assertEquals(1, lost)
        system.fail(system.tasks.single())
        run.await()
        runCurrent()
        assertEquals(1, lost)
    }

    @Test
    fun anotherTokenOrAddressStartsOver() = runTest {
        val run = launch { transfer.fetch() }
        runCurrent()
        system.progress(system.tasks.single(), 3_000)
        run.cancelAndJoin()

        // The system would repeat the first request, with the token that the sign-out has ended.
        val other = launch { transfer.fetch(headers = auth("tok2")) }
        runCurrent()
        assertNull(system.tasks.single().resumedWith)
        other.cancelAndJoin()
    }

    @Test
    fun aDownloadGoesOnWhileTheAppIsGoneAndIsFoundAgain() = runTest {
        // The app ends without a word: nothing is stopped.
        system.start(name, requestKey(url, headers), url, headers, null)
        fs.createDirectories(part.parent!!)
        system.tasks.single().bytes = 1_500

        val run = async { transfer.fetch() }
        runCurrent()
        assertEquals(1, system.started.size) // the one that runs, not a second one
        assertEquals(1_500, transfer.kept(part))
        system.finish(system.tasks.single())
        assertEquals(5_000, run.await())
    }

    @Test
    fun aDownloadThatFinishedWhileTheAppWasGoneIsTaken() = runTest {
        system.start(name, requestKey(url, headers), url, headers, null)
        fs.createDirectories(part.parent!!)
        system.finish(system.tasks.single()) // told to the new app before its queue asks

        assertEquals(5_000, transfer.fetch())
        assertEquals(1, system.started.size)
        assertContentEquals(bytes, read(part))
        assertEquals(listOf("media.mkv.part"), besides())
    }

    @Test
    fun anUpdatedAppKeepsItsDownloads() {
        val before = mapOf("Authorization" to "MediaBrowser Device=\"Phone\", Version=\"1.0\", Token=\"tok\"")
        val after = mapOf("Authorization" to "MediaBrowser Device=\"New name\", Version=\"1.1\", Token=\"tok\"")
        assertEquals(requestKey(url, before), requestKey(url, after))
        assertFalse(requestKey(url, before) == requestKey(url, auth("other")))
        assertFalse(requestKey(url, before) == requestKey("$url?x", before))
    }

    @Test
    fun aFileThatIsWholeAlreadyIsNotAskedForAgain() = runTest {
        fs.createDirectories(part.parent!!)
        fs.sink(part).buffered().use { it.write(bytes) }
        assertEquals(5_000, transfer.fetch(expected = 5_000))
        assertTrue(system.started.isEmpty())
    }

    @Test
    fun theStartOfAFileFromATransferInTheAppGivesWay() = runTest {
        fs.createDirectories(part.parent!!)
        fs.sink(part).buffered().use { it.write(bytes, 0, 100) }
        val run = async { transfer.fetch(expected = 5_000) }
        runCurrent()
        system.finish(system.tasks.single())
        assertEquals(5_000, run.await())
        assertContentEquals(bytes, read(part))
    }

    @Test
    fun refusalsAreTheSameFailuresAsInTheApp() = runTest {
        suspend fun answer(status: Int, by: String? = url): TransferException {
            val run = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
            runCurrent()
            system.finish(system.tasks.single(), "no".encodeToByteArray(), status, answeredBy = by)
            assertFalse(fs.exists(part))
            return run.await().exceptionOrNull() as TransferException
        }
        assertTrue(answer(404) is TransferException.NotFound)
        assertTrue(answer(401) is TransferException.Unauthorized)
        assertEquals(401, (answer(401, by = "http://elsewhere/x") as TransferException.Http).status) // it never got the token
        assertEquals(503, (answer(503) as TransferException.Http).status)
        assertEquals(emptyList(), besides()) // nothing of a refusal stays
    }

    @Test
    fun aRefusalOfAnEarlierSessionSaysNothingAboutThisOne() = runTest {
        system.start(name, requestKey(url, auth("old")), url, auth("old"), null)
        fs.createDirectories(part.parent!!)
        system.finish(system.tasks.single(), "no".encodeToByteArray(), status = 401)

        val run = async { transfer.fetch() }
        runCurrent()
        system.finish(system.tasks.single())
        assertEquals(5_000, run.await())
    }

    @Test
    fun aRefusalFromBeforeItsTurnIsAskedForAgain() = runTest {
        transfer.prepare(listOf(next("m2")), null)
        system.finish(system.tasks.single(), "restarting".encodeToByteArray(), status = 404)
        assertEquals(0, transfer.kept(next("m2").part))
        val run = async { transfer.run(next("m2").url, headers, next("m2").part, null) {} }
        runCurrent()
        system.finish(system.tasks.single())
        assertEquals(5_000, run.await())
    }

    @Test
    fun aPageInPlaceOfTheFileIsNotTheFile() = runTest {
        val run = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        val task = system.tasks.single()
        val temp = Path(root, "page").also { file -> fs.sink(file).buffered().use { it.write("<html>Sign in</html>".encodeToByteArray()) } }
        system.tasks.clear()
        system.listener!!.finished(task.name, task.key, temp, SystemAnswer(200, 20, null, "text/html; charset=utf-8"))
        assertTrue(run.await().exceptionOrNull() is TransferException.Http)
        assertFalse(fs.exists(part))
    }

    @Test
    fun aBodyOfTheWrongSizeIsNotTheFile() = runTest {
        val short = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        system.finish(system.tasks.single(), total = 6_000)
        assertTrue(short.await().exceptionOrNull() is TransferException.Network)
        val long = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        system.finish(system.tasks.single(), total = 4_000)
        assertTrue(long.await().exceptionOrNull() is TransferException.SizeMismatch)
        assertEquals(emptyList(), besides())
    }

    @Test
    fun aFailedDownloadGoesOnFromWhatTheSystemKept() = runTest {
        val run = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        system.fail(system.tasks.single(), resume = SystemResumeData(2_000, "rest".encodeToByteArray()))
        assertTrue(run.await().exceptionOrNull() is TransferException.Network)
        assertEquals(2_000, transfer.kept(part))

        val second = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        assertEquals("rest", system.tasks.single().resumedWith?.decodeToString())
        system.fail(system.tasks.single(), resume = null)
        second.await()
        val fresh = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        system.fail(system.tasks.single(), noSpace = true)
        assertTrue(fresh.await().exceptionOrNull() is TransferException.DiskWrite)
    }

    @Test
    fun whatACallbackThrowsStopsTheDownloadAndIsPassedOn() = runTest {
        val run = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch { throw IllegalStateException("no room") } } }
        runCurrent()
        system.progress(system.tasks.single(), 1_000)
        assertEquals("no room", run.await().exceptionOrNull()?.message)
        assertTrue(system.tasks.isEmpty())
        assertEquals(1_000, transfer.kept(part))
    }

    @Test
    fun aDeletedDownloadLeavesNothingBehind() = runTest {
        val run = launch { transfer.fetch() }
        runCurrent()
        val task = system.tasks.single()
        system.progress(task, 1_000)
        run.cancelAndJoin()
        deleteTree(part.parent!!)
        system.finish(task) // it had ended just before it was stopped
        system.fail(task, resume = SystemResumeData(1, byteArrayOf(1)))
        assertFalse(fs.exists(part.parent!!))
    }

    private fun next(id: String, token: String = "tok") = NextFile("http://h/Videos/$id/stream", auth(token), Path(root, "srv", "u1", id, "media.mkv.part"))

    @Test
    fun theNextFilesAreStartedInOrderAndThoseNoLongerWantedAreStopped() = runTest {
        val run = async { transfer.fetch() }
        runCurrent()
        transfer.prepare(listOf(next("m2"), next("m3")), null)
        assertEquals(listOf("m1", "m2", "m3"), system.tasks.map { it.name.split('/')[2] })
        transfer.prepare(listOf(next("m2"), next("m3")), null) // nothing new
        assertEquals(3, system.started.size)

        system.tasks[2].bytes = 700
        transfer.prepare(listOf(next("m2")), null) // m3 was paused
        assertEquals(listOf("m1", "m2"), system.tasks.map { it.name.split('/')[2] }) // and the running one goes on
        assertEquals(700, transfer.kept(next("m3").part))

        // m2 comes in while m1 is still running, and is there when its turn comes.
        system.finish(system.tasks[1])
        assertFalse(run.isCompleted)
        transfer.prepare(listOf(next("m2")), null)
        assertEquals(3, system.started.size)
        system.finish(system.tasks.single())
        run.await()
        assertEquals(5_000, transfer.run(next("m2").url, headers, next("m2").part, null) {})
        assertEquals(3, system.started.size)
    }

    @Test
    fun theFileWhoseTurnItIsGoesOnBeforeItIsAskedFor() = runTest {
        transfer.prepare(listOf(next("m2"), next("m3")), null)
        transfer.prepare(listOf(next("m3")), next("m2").part) // the queue is still asking the server about m2
        assertEquals(listOf("m2", "m3"), system.tasks.map { it.name.split('/')[2] })
        transfer.prepare(listOf(next("m3")), null) // m2 failed there
        assertEquals(listOf("m3"), system.tasks.map { it.name.split('/')[2] })
    }

    private fun order() = system.tasks.map { it.name.split('/')[2] }

    @Test
    fun aFileThatComesBackIntoTheQueueIsStartedInItsPlace() = runTest {
        transfer.prepare(listOf(next("m2"), next("m3"), next("m4")), null)
        transfer.prepare(listOf(next("m3"), next("m4")), null) // m2 is paused
        system.tasks[0].bytes = 800
        transfer.prepare(listOf(next("m2"), next("m3"), next("m4")), null)
        assertEquals(listOf("m2", "m3", "m4"), order())
        assertEquals("go on from 800", system.tasks[1].resumedWith?.decodeToString()) // m3 lost nothing
    }

    @Test
    fun theFileWhoseTurnItIsGoesBeforeTheOthersWhenItStartsAgain() = runTest {
        transfer.prepare(listOf(next("m2"), next("m3")), null)
        val run = launch { transfer.fetch() }
        runCurrent()
        assertEquals(listOf("m1", "m2", "m3"), order())
        run.cancelAndJoin()
    }

    @Test
    fun inTheBackgroundNothingIsStartedAgainForTheOrder() = runTest {
        val away = SystemFileTransfer(system, root, mayReorder = { false })
        away.prepare(listOf(next("m2"), next("m3")), null)
        val run = launch { away.fetch() }
        runCurrent()
        assertEquals(listOf("m2", "m3", "m1"), order())
        assertEquals(3, system.started.size)
        run.cancelAndJoin()
    }

    @Test
    fun aFileThatComesInWhileItIsStoppedForTheOrderIsKept() = runTest {
        transfer.prepare(listOf(next("m3")), null)
        system.duringStop = { system.finish(system.tasks.single()) }
        transfer.prepare(listOf(next("m2"), next("m3")), null)
        assertEquals(listOf("m2"), order())
        assertEquals(5_000, transfer.kept(next("m3").part))
    }

    @Test
    fun aFileWhoseEndIsToldWhileItIsLookedForIsKept() = runTest {
        system.start(name, requestKey(url, headers), url, headers, null)
        val ended = system.tasks.single()
        fs.createDirectories(part.parent!!)
        system.tasks.clear() // done, and no longer listed, but not told yet
        system.duringRunning = { system.finish(ended) }
        assertEquals(5_000, transfer.fetch())
        assertEquals(1, system.started.size)
    }

    @Test
    fun aRefusalToGoOnStartsOverInsteadOfEndingTheSession() = runTest {
        val run = launch { transfer.fetch() }
        runCurrent()
        system.progress(system.tasks.single(), 1_000)
        run.cancelAndJoin()
        val again = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        system.finish(system.tasks.single(), "no".encodeToByteArray(), status = 401)
        assertTrue(again.await().exceptionOrNull() is TransferException.Network)
        val fresh = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transfer.fetch() } }
        runCurrent()
        assertNull(system.tasks.single().resumedWith)
        system.finish(system.tasks.single(), "no".encodeToByteArray(), status = 401)
        assertTrue(fresh.await().exceptionOrNull() is TransferException.Unauthorized)
    }

    @Test
    fun whatWasFetchedAheadCountsAsHere() = runTest {
        transfer.prepare(listOf(next("m2"), next("m3")), null)
        system.tasks[1].bytes = 900
        assertEquals(900, transfer.kept(next("m3").part))
        system.finish(system.tasks[0])
        assertEquals(5_000, transfer.kept(next("m2").part))
    }

    @Test
    fun aNewSessionStartsTheNextFilesAgainWithItsToken() = runTest {
        transfer.prepare(listOf(next("m2")), null)
        transfer.prepare(listOf(next("m2", token = "tok2")), null)
        assertEquals(auth("tok2"), system.tasks.single().headers)
        transfer.prepare(emptyList(), null) // signed out
        assertTrue(system.tasks.isEmpty())
    }

    @Test
    fun theWholeSizeIsReadFromAContentRange() {
        assertEquals(1000, contentRangeTotal("bytes 100-999/1000"))
        assertNull(contentRangeTotal("bytes 100-999/*"))
        assertNull(contentRangeTotal(null))
        assertNull(contentRangeTotal("bytes"))
    }
}

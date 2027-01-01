package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.MediaSegmentDto
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.credentials
import dev.jellyfinrust.client.data.db.DownloadDao
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.Owner
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.RangeServer
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.inMemoryDb
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.testing.testSession
import dev.jellyfinrust.client.ui.downloads.DownloadActions
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import kotlinx.io.readString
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

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadManagerTest {
    private val root = Path(SystemTemporaryDirectory, "jfr-dm-${System.nanoTime()}")
    private val dirs = AppDirs(root)
    private val owner = Owner("srv1", "u1")
    private val clientInfo = ClientInfo("Test", "dev1")
    private val movieBytes = Random(1).nextBytes(200_000)
    private val episodeBytes = mapOf(
        "e1" to Random(11).nextBytes(40_000),
        "e2" to Random(12).nextBytes(40_000),
        "e3" to Random(13).nextBytes(40_000),
    )
    private val externalSub = MediaStream(index = 2, type = "Subtitle", codec = "srt", language = "eng", isExternal = true)
    private val embeddedSub = MediaStream(index = 1, type = "Subtitle", codec = "subrip", isExternal = false)

    @AfterTest
    fun cleanUp() = deleteTree(root)

    private fun deleteTree(path: Path) {
        val meta = SystemFileSystem.metadataOrNull(path) ?: return
        if (meta.isDirectory) SystemFileSystem.list(path).forEach(::deleteTree)
        SystemFileSystem.delete(path)
    }

    private fun read(path: Path): ByteArray = SystemFileSystem.source(path).buffered().use { it.readByteArray() }
    private fun exists(path: Path) = SystemFileSystem.exists(path)

    /** Counts progress writes, to check the throttle, and can fail the queue lookup. */
    private class CountingDao(private val real: DownloadDao) : DownloadDao by real {
        var progressWrites = 0
        var failNextQueued = 0

        /** The next state change to this state throws once. */
        var failStateChangeTo: DownloadState? = null

        override suspend fun updateState(serverId: String, userId: String, itemId: String, state: DownloadState, error: String?) {
            if (state == failStateChangeTo) {
                failStateChangeTo = null
                throw IllegalStateException("disk I/O error")
            }
            real.updateState(serverId, userId, itemId, state, error)
        }

        override suspend fun nextQueued(serverId: String, userId: String): DownloadEntity? {
            if (failNextQueued > 0) {
                failNextQueued--
                throw IllegalStateException("database is locked")
            }
            return real.nextQueued(serverId, userId)
        }

        /** Holds each progress write this long, cancel or not (a slow disk): stopping the transfer waits for it. */
        var progressWriteMs = 0L
        var writingProgress = false

        override suspend fun updateProgress(serverId: String, userId: String, itemId: String, bytes: Long) {
            progressWrites++
            if (progressWriteMs > 0) {
                withContext(NonCancellable) {
                    writingProgress = true
                    delay(progressWriteMs)
                    writingProgress = false
                }
            }
            real.updateProgress(serverId, userId, itemId, bytes)
        }

        /** Runs after each row delete. */
        var afterDelete: (itemId: String) -> Unit = {}

        /** Holds each row delete after the first this long, as a batch of big files does. */
        var deleteMs = 0L
        private var deletes = 0

        override suspend fun delete(serverId: String, userId: String, itemId: String) {
            if (deletes++ > 0) delay(deleteMs)
            real.delete(serverId, userId, itemId)
            afterDelete(itemId)
        }

        /** Holds each write of a finished row this long: its transfer is through, but the table doesn't say so yet. */
        var doneWriteMs = 0L

        override suspend fun upsert(download: DownloadEntity) {
            if (doneWriteMs > 0 && download.state == DownloadState.Done) delay(doneWriteMs)
            real.upsert(download)
        }

        /** Runs between a read of the running and queued rows and its answer, which is old by then. */
        var afterActiveRead: suspend () -> Unit = {}

        override fun observeActive(serverId: String, userId: String) = real.observeActive(serverId, userId).onEach { afterActiveRead() }
    }

    private inner class Harness(val test: TestScope, start: Boolean = true, transfer: FileTransfer? = null) {
        val dispatcher = StandardTestDispatcher(test.testScheduler)
        val server = MockServer(dispatcher)
        val db = inMemoryDb(dispatcher)
        val dao = CountingDao(db.downloadDao())
        val containers = db.offlineContainerDao()
        val session = MutableStateFlow<Session?>(testSession)
        var free = 1L shl 50
        val http = createHttpClient(server.engine)
        val api = JellyfinApi(http, clientInfo, decodeContext = dispatcher) { session.value?.credentials() }
        val ranges = mutableMapOf<String, RangeServer>()
        val rejected = mutableListOf<String>()
        val ended = mutableListOf<DownloadEnded>()
        var progressed = 0
        /** Whether the server as a whole is unreachable (not just one stream failing). */
        val serverDown = MutableStateFlow(false)

        /** What the manager's waitForServer does; by default it follows [serverDown]. */
        var serverWait: suspend () -> Boolean = { if (!serverDown.value) false else { serverDown.first { !it }; true } }
        val manager = DownloadManager(
            scope = test.backgroundScope,
            dao = dao,
            containers = containers,
            api = api,
            transfer = transfer ?: DownloadTransfer(http),
            assets = DownloadAssets(http, dirs, clientInfo),
            dirs = dirs,
            fs = SystemFileSystem,
            freeBytes = { free },
            session = session,
            clientInfo = clientInfo,
            clock = { test.testScheduler.currentTime },
            // Like SessionRepository: a rejected token signs out.
            onUnauthorized = { token -> rejected += token; session.value = null },
            waitForServer = { serverWait() },
            onEnded = { ended += it },
            onProgressed = { progressed++ },
            ioContext = dispatcher,
        )

        init {
            if (start) manager.start()
        }

        fun serve(item: BaseItemDto, bytes: ByteArray, streams: List<MediaStream> = emptyList(), container: String = "mkv"): RangeServer {
            val dto = item.copy(mediaSources = listOf(MediaSourceInfo(item.id, container, bytes.size.toLong(), mediaStreams = streams)))
            server.json("/Users/u1/Items/${item.id}", ApiJson.encodeToString(BaseItemDto.serializer(), dto))
            server.json("/Users/u2/Items/${item.id}", ApiJson.encodeToString(BaseItemDto.serializer(), dto))
            serveImage(item.id)
            return RangeServer(bytes).also { range ->
                ranges[item.id] = range
                server.on("/Videos/${item.id}/stream") { range.handle(this, it) }
            }
        }

        fun serveImage(id: String) = server.on("/Items/$id/Images/Primary") {
            respond(byteArrayOf(1, 2, 3, id.length.toByte()), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
        }

        fun serveMovie(): RangeServer {
            server.on("/Videos/m1/m1/Subtitles/2/Stream.srt") {
                respond("WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/vtt; charset=utf-8"))
            }
            return serve(movie("m1", "Test Movie"), movieBytes, listOf(embeddedSub, externalSub))
        }

        /** More episodes the server lists, after e1 to e3 (for example missing ones, without a file). */
        val extraEpisodes = mutableListOf<BaseItemDto>()

        fun serveSeries() {
            server.json("/Users/u1/Items/s1", ApiJson.encodeToString(BaseItemDto.serializer(), series("s1", "Test Show")))
            serveImage("s1")
            val seasons = listOf(
                BaseItemDto(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1, seriesId = "s1"),
                BaseItemDto(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2, seriesId = "s1"),
            )
            seasons.forEach { serveImage(it.id) }
            server.json("/Shows/s1/Seasons", ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(seasons, seasons.size)))
            server.json("/Users/u1/Items/season-1", ApiJson.encodeToString(BaseItemDto.serializer(), seasons[0]))
            server.json("/Users/u1/Items/season-2", ApiJson.encodeToString(BaseItemDto.serializer(), seasons[1]))
            // Out of order on purpose: the queue must follow season and episode numbers.
            val episodes = listOf(episode("e3", season = 2, number = 1), episode("e2", number = 2), episode("e1", number = 1))
                .map { it.copy(mediaSources = listOf(MediaSourceInfo(it.id, "mp4", episodeBytes.getValue(it.id).size.toLong()))) }
            episodes.forEach { serve(it, episodeBytes.getValue(it.id), container = "mp4") }
            server.on("/Shows/s1/Episodes") { request ->
                val season = request.url.parameters["seasonId"]
                val list = (episodes + extraEpisodes).filter { season == null || it.seasonId == season }
                respond(
                    ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(list, list.size)),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        }

        suspend fun await(itemId: String, state: DownloadState): DownloadEntity =
            withTimeout(600_000) { manager.observe(itemId).first { it?.state == state } }!!

        suspend fun row(itemId: String) = dao.get(owner.serverId, owner.userId, itemId)

        fun streamRequests() = server.requests.filter { it.url.encodedPath.startsWith("/Videos/") && it.url.encodedPath.endsWith("/stream") }
            .map { it.url.encodedPath.removePrefix("/Videos/").removeSuffix("/stream") }
    }

    @Test
    fun movieDownloadsToFinalPathAndDone() = runTest {
        val h = Harness(this)
        h.serveMovie()

        h.manager.requestItem("m1")
        val done = h.await("m1", DownloadState.Done)

        val media = dirs.mediaFile(owner, "m1", "mkv")
        assertContentEquals(movieBytes, read(media))
        assertFalse(exists(dirs.partFile(owner, "m1", "mkv")))
        assertEquals(movieBytes.size.toLong(), done.downloadedBytes)
        assertEquals(movieBytes.size.toLong(), done.expectedBytes)
        assertEquals("Movie", done.kind)
        assertEquals("Test Movie", done.title)
        assertEquals("m1", done.mediaSourceId)
        assertTrue(exists(dirs.imageFile(owner, "m1")))
        // The server sent WebVTT for the .srt request, so the file is stored as what it is.
        val sub = dirs.subtitleFile(owner, "m1", 2, "vtt")
        assertTrue(SystemFileSystem.source(sub).buffered().use { it.readString() }.startsWith("WEBVTT"))
        val stream = h.server.requests.first { it.url.encodedPath == "/Videos/m1/stream" }
        assertTrue(stream.headers[HttpHeaders.Authorization]!!.contains("Token=\"tok\""))
        assertEquals("true", stream.url.parameters["static"])

        val local = assertNotNull(h.manager.localMedia("m1"))
        assertEquals(media.toString(), local.path)
        assertEquals("Test Movie", local.item.name)
        assertNull(local.item.mediaSources)
        assertEquals(listOf(ExternalSubtitle(2, sub.toString(), "eng", null)), local.subtitles)
    }

    @Test
    fun storedMetadataKeepsOnlyExternalSubtitles() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        val row = h.await("m1", DownloadState.Done)

        val stored = ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson)
        assertEquals("m1", stored.mediaSourceId)
        assertEquals(listOf(externalSub), stored.subtitles)
        assertNull(stored.item.mediaSources)
    }

    @Test
    fun storedMetadataKeepsTheAudioAndSubtitleStreamsForTheMenus() = runTest {
        val h = Harness(this)
        val video = MediaStream(index = 0, type = "Video", codec = "h264")
        val audio = MediaStream(index = 1, type = "Audio", codec = "ac3", language = "eng", title = "Surround", channels = 6, isDefault = true)
        h.server.on("/Videos/m1/m1/Subtitles/2/Stream.srt") {
            respond("WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/vtt; charset=utf-8"))
        }
        h.serve(movie("m1", "Test Movie"), movieBytes, listOf(video, audio, embeddedSub, externalSub))
        h.manager.requestItem("m1")
        val row = h.await("m1", DownloadState.Done)

        val streams = listOf(audio, embeddedSub, externalSub)
        assertEquals(streams, ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson).streams)
        assertEquals(streams, assertNotNull(h.manager.localMedia("m1")).streams)
    }

    @Test
    fun aDownloadSavedBeforeStreamsWereKeptStillLoads() {
        val old = ApiJson.decodeFromString(StoredItem.serializer(), """{"item":{"Id":"m1","Name":"Old"},"mediaSourceId":"m1","subtitles":[]}""")
        assertEquals(emptyList(), old.streams)
        assertEquals(emptyList(), old.segments)
    }

    @Test
    fun seriesQueuesAllEpisodesOnceInOrder() = runTest {
        val h = Harness(this)
        h.serveSeries()

        h.manager.requestSeries("s1")
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)
        h.await("e1", DownloadState.Done)
        h.await("e2", DownloadState.Done)

        val rows = h.manager.downloads().first()
        assertEquals(listOf("e1", "e2", "e3"), rows.map { it.itemId })
        assertEquals(listOf(10_001L, 10_002L, 20_001L), rows.map { it.sortKey })
        assertTrue(rows.all { it.seriesId == "s1" && it.kind == "Episode" })
        assertEquals(listOf("e1", "e2", "e3"), h.streamRequests())
        val containers = h.manager.containers().first()
        assertEquals(setOf("s1" to "Series", "season-1" to "Season", "season-2" to "Season"), containers.map { it.itemId to it.kind }.toSet())
        for (id in listOf("e1", "e2", "e3")) {
            assertContentEquals(episodeBytes.getValue(id), read(dirs.mediaFile(owner, id, "mp4")))
        }
        assertTrue(exists(dirs.imageFile(owner, "s1")))
        assertTrue(exists(dirs.imageFile(owner, "season-1")))
        assertTrue(exists(dirs.imageFile(owner, "season-2")))
    }

    @Test
    fun episodesWithoutAFileAreNotQueued() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.extraEpisodes += episode("e4", number = 3) // listed, but no media source
        h.extraEpisodes += episode("e9", season = 9, number = 1)
        // Announced, not out yet: listed as Virtual (a server could still list a source for it).
        h.extraEpisodes += episode("e5", number = 4).copy(locationType = "Virtual", mediaSources = listOf(MediaSourceInfo("e5", "mp4", 10)))

        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)

        assertEquals(listOf("e1", "e2", "e3"), h.manager.downloads().first().map { it.itemId })
        assertTrue(h.manager.containers().first().none { it.itemId == "season-9" }, "no season row for a season with nothing to download")
        val episodesRequest = h.server.requests.first { it.url.encodedPath == "/Shows/s1/Episodes" }
        assertTrue("MediaSources" in episodesRequest.url.parameters["Fields"].orEmpty())
    }

    @Test
    fun aShowWithNothingToDownloadWritesNothing() = runTest {
        val h = Harness(this)
        h.serveSeries()
        val missing = listOf(episode("e4", number = 3), episode("e5", season = 2, number = 2)) // listed without a file
        h.server.json("/Shows/s1/Episodes", ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(missing, missing.size)))

        val series = runCatching { h.manager.requestSeries("s1") }.exceptionOrNull()
        val season = runCatching { h.manager.requestSeason("s1", "season-1") }.exceptionOrNull()

        assertEquals("There is nothing to download here", series?.message)
        assertEquals("There is nothing to download here", season?.message)
        assertTrue(h.manager.containers().first().isEmpty(), "no show or season rows nothing would ever clean up")
    }

    @Test
    fun aSessionChangeDuringARequestQueuesNothing() = runTest {
        val h = Harness(this)
        h.serveMovie()
        val bob = testSession.copy(userId = "u2", userName = "bob", token = "tok2")
        val m1 = movie("m1", "Test Movie").copy(mediaSources = listOf(MediaSourceInfo("m1", "mkv", movieBytes.size.toLong())))
        h.server.on("/Users/u1/Items/m1") {
            h.session.value = bob // alice signs out and bob signs in while her request is on the way
            respond(ApiJson.encodeToString(BaseItemDto.serializer(), m1), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }

        val failure = runCatching { h.manager.requestItem("m1") }.exceptionOrNull()

        assertNotNull(failure)
        assertNull(h.dao.get("srv1", "u1", "m1"))
        assertNull(h.dao.get("srv1", "u2", "m1"))
    }

    @Test
    fun aSessionChangeAsTheStreamAnswersPutsTheRowBackWithoutAnyCallAsTheNewUser() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        val bob = testSession.copy(userId = "u2", userName = "bob", token = "tok2")
        h.server.on("/Videos/m1/stream") {
            h.session.value = bob // alice signs out and bob signs in while her stream is answering
            range.handle(this, it)
        }

        h.manager.requestItem("m1")
        advanceTimeBy(60_000)
        runCurrent()

        val row = h.dao.get("srv1", "u1", "m1")!!
        assertEquals(DownloadState.Queued, row.state, "back in alice's queue")
        assertNull(row.error)
        assertTrue(h.server.requests.none { it.url.encodedPath.startsWith("/Users/u2/") }, "nothing asked as bob")
    }

    @Test
    fun aSessionChangeDuringASeriesRequestQueuesNothing() = runTest {
        val h = Harness(this)
        h.serveSeries()
        val bob = testSession.copy(userId = "u2", userName = "bob", token = "tok2")
        h.server.on("/Users/u1/Items/s1") {
            h.session.value = bob // the rest of the request runs as bob
            respond(ApiJson.encodeToString(BaseItemDto.serializer(), series("s1", "Test Show")), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }

        val failure = runCatching { h.manager.requestSeries("s1") }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(h.manager.downloads().first().isEmpty(), "nothing for bob")
        h.session.value = testSession
        assertTrue(h.manager.downloads().first().isEmpty(), "nothing for alice")
        assertTrue(h.manager.containers().first().isEmpty())
    }

    @Test
    fun anUnsafeIdQueuesNothingOfTheRequest() = runTest {
        val h = Harness(this, start = false)
        h.serveSeries()
        val bad = episode("e/6", season = 2, number = 2)
        h.extraEpisodes += bad.copy(mediaSources = listOf(MediaSourceInfo("e6", "mp4", 10)))

        val failure = runCatching { h.manager.requestSeries("s1") }.exceptionOrNull()

        assertIs<IllegalArgumentException>(failure)
        assertTrue(h.manager.downloads().first().isEmpty(), "nothing half-queued")
        assertTrue(h.manager.containers().first().isEmpty())
    }

    @Test
    fun seasonQueuesOnlyItsEpisodes() = runTest {
        val h = Harness(this)
        h.serveSeries()

        h.manager.requestSeason("s1", "season-1")
        h.await("e2", DownloadState.Done)

        assertEquals(listOf("e1", "e2"), h.manager.downloads().first().map { it.itemId })
        assertEquals(setOf("s1", "season-1"), h.manager.containers().first().map { it.itemId }.toSet())
    }

    @Test
    fun singleEpisodeWritesItsSeriesAndSeason() = runTest {
        val h = Harness(this)
        h.serveSeries()

        h.manager.requestItem("e2")
        h.await("e2", DownloadState.Done)

        assertEquals(setOf("s1", "season-1"), h.manager.containers().first().map { it.itemId }.toSet())
    }

    @Test
    fun singleEpisodeOfAHiddenSeriesStillDownloads() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.server.json("/Users/u1/Items/s1", "", HttpStatusCode.NotFound)

        h.manager.requestItem("e2")
        h.await("e2", DownloadState.Done)

        val series = h.manager.containers().first().single { it.itemId == "s1" }
        assertEquals("Series s1", series.title) // made up from the episode's series name
    }

    @Test
    fun anItemWithoutAFileIsNotQueued() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.server.json("/Users/u1/Items/e4", ApiJson.encodeToString(BaseItemDto.serializer(), episode("e4", number = 3))) // a missing episode

        val failure = runCatching { h.manager.requestItem("e4") }.exceptionOrNull()

        assertEquals("This item has no file to download", failure?.message)
        assertNull(h.row("e4"))
        assertTrue(h.manager.containers().first().isEmpty())
    }

    @Test
    fun seasonAndSeriesOfAHiddenSeriesStillDownload() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.server.json("/Users/u1/Items/s1", "", HttpStatusCode.NotFound)

        h.manager.requestSeason("s1", "season-1")
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)

        assertEquals(listOf("e1", "e2", "e3"), h.manager.downloads().first().map { it.itemId })
        assertEquals("Series s1", h.manager.containers().first().single { it.itemId == "s1" }.title)
    }

    @Test
    fun aHiddenSeriesWhoseSeasonListIsHiddenTooStillDownloads() = runTest {
        val h = Harness(this)
        h.serveSeries()
        // Upstream hides a series' season list under the same rule as the series itself.
        h.server.json("/Users/u1/Items/s1", "", HttpStatusCode.NotFound)
        h.server.json("/Shows/s1/Seasons", "", HttpStatusCode.NotFound)

        h.manager.requestSeason("s1", "season-1")
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)

        assertEquals(listOf("e1", "e2", "e3"), h.manager.downloads().first().map { it.itemId })
        val containers = h.manager.containers().first().associate { it.itemId to it.title }
        assertEquals(mapOf("s1" to "Series s1", "season-1" to "Season 1", "season-2" to "Season 2"), containers)
    }

    @Test
    fun doneItemIsNotQueuedAgain() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)

        h.manager.requestItem("m1")
        runCurrent()

        assertEquals(DownloadState.Done, h.row("m1")!!.state)
        assertEquals(1, h.ranges.getValue("m1").requestCount)
    }

    @Test
    fun oneAtATime() = runTest {
        val h = Harness(this)
        val first = h.serve(movie("m1"), movieBytes).apply { chunkDelayMs = 100 }
        val second = h.serve(movie("m2"), movieBytes).apply { chunkDelayMs = 100 }
        var firstStateWhenSecondStarted: DownloadState? = null
        h.server.on("/Videos/m2/stream") {
            firstStateWhenSecondStarted = h.row("m1")?.state
            second.handle(this, it)
        }

        h.manager.requestItem("m1")
        h.manager.requestItem("m2")
        advanceTimeBy(300)
        runCurrent()
        assertEquals(DownloadState.Downloading, h.row("m1")!!.state)
        assertEquals(DownloadState.Queued, h.row("m2")!!.state)

        h.await("m2", DownloadState.Done)
        assertEquals(DownloadState.Done, firstStateWhenSecondStarted)
        assertEquals(1, first.requestCount)
    }

    @Test
    fun pauseKeepsPartAndResumeContinues() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { chunkDelayMs = 100 }
        val part = dirs.partFile(owner, "m1", "mkv")

        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()
        h.manager.pause("m1")

        val paused = h.row("m1")!!
        assertEquals(DownloadState.Paused, paused.state)
        val kept = SystemFileSystem.metadataOrNull(part)!!.size
        assertTrue(kept in 1 until movieBytes.size, "kept $kept")
        assertEquals(kept, paused.downloadedBytes)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, range.requestCount)
        assertNull(h.manager.localMedia("m1"))

        h.manager.resume("m1")
        h.await("m1", DownloadState.Done)

        assertEquals(listOf(null, "bytes=$kept-"), range.ranges)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun pausingAQueuedItemSkipsIt() = runTest {
        val h = Harness(this)
        h.serve(movie("m1"), movieBytes).chunkDelayMs = 100
        val second = h.serve(movie("m2"), movieBytes)
        h.manager.requestItem("m1")
        h.manager.requestItem("m2")
        runCurrent()

        h.manager.pause("m2")
        h.await("m1", DownloadState.Done)
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(DownloadState.Paused, h.row("m2")!!.state)
        assertEquals(0, second.requestCount)
    }

    @Test
    fun restartRecoversDownloading() = runTest {
        val h = Harness(this, start = false)
        val range = h.serveMovie()
        h.manager.requestItem("m1") // queued, but no worker yet
        h.dao.updateState("srv1", "u1", "m1", DownloadState.Downloading, null) // as if the app quit mid-download
        val part = dirs.partFile(owner, "m1", "mkv")
        SystemFileSystem.createDirectories(part.parent!!)
        SystemFileSystem.sink(part).buffered().use { it.write(movieBytes, 0, 50_000) }

        h.manager.start()
        h.await("m1", DownloadState.Done)

        assertEquals(listOf<String?>("bytes=50000-"), range.ranges)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun queueSurvivesADatabaseError() = runTest {
        val h = Harness(this, start = false)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.dao.failNextQueued = 1

        h.manager.start()
        h.await("m1", DownloadState.Done)

        assertEquals(0, h.dao.failNextQueued)
    }

    @Test
    fun anErrorWhileRecordingAFailureStillEndsTheDownload() = runTest {
        val h = Harness(this)
        h.serveMovie().status = HttpStatusCode.NotFound
        h.dao.failStateChangeTo = DownloadState.Failed // writing "Removed from the server" fails

        h.manager.requestItem("m1")
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Download stopped unexpectedly", failed.error)
    }

    @Test
    fun downloadingAgainRightAfterDeleteKeepsTheNewDownload() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { chunkDelayMs = 100 }
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()

        val delete = async { h.manager.delete("m1") }
        val again = async { h.manager.requestItem("m1") }
        delete.await()
        again.await()
        range.chunkDelayMs = 0
        h.await("m1", DownloadState.Done)

        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
        assertTrue(exists(dirs.imageFile(owner, "m1")))
        assertTrue(exists(dirs.subtitleFile(owner, "m1", 2, "vtt")))
    }

    @Test
    fun downloadPressedWhileADeleteIsStillStoppingTheTransferIsntLost() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { chunkDelayMs = 100 }
        h.manager.requestItem("m1")
        advanceTimeBy(300)
        runCurrent()
        h.dao.progressWriteMs = 5_000
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(h.dao.writingProgress, "the transfer is in a write that a cancel must wait for")

        val delete = async { h.manager.delete("m1") }
        runCurrent() // the delete has cancelled the transfer and waits for it to stop
        val again = async { h.manager.requestItem("m1") }
        runCurrent()
        h.dao.progressWriteMs = 0
        range.chunkDelayMs = 0
        delete.await()
        again.await()

        assertNotNull(h.row("m1"), "the new request outlives the delete before it")
        h.await("m1", DownloadState.Done)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun downloadingAnEpisodeAgainRightAfterDeleteKeepsItsShow() = runTest {
        val h = Harness(this)
        h.serveSeries()
        val range = h.ranges.getValue("e1").apply { chunkDelayMs = 100; chunkSize = 4_000 }
        h.manager.requestItem("e1")
        advanceTimeBy(300)
        runCurrent()

        val delete = async { h.manager.delete("e1") }
        val again = async { h.manager.requestItem("e1") }
        delete.await()
        again.await()
        range.chunkDelayMs = 0
        h.await("e1", DownloadState.Done)

        assertContentEquals(episodeBytes.getValue("e1"), read(dirs.mediaFile(owner, "e1", "mp4")))
        assertTrue(exists(dirs.imageFile(owner, "e1")))
        assertEquals(setOf("s1", "season-1"), h.manager.containers().first().map { it.itemId }.toSet())
    }

    @Test
    fun streamRejectingTheTokenSignsOutAndKeepsTheQueue() = runTest {
        val h = Harness(this, start = false)
        h.serveMovie().status = HttpStatusCode.Unauthorized
        val second = h.serve(movie("m2"), movieBytes)
        h.manager.requestItem("m1")
        h.manager.requestItem("m2")

        h.manager.start()
        runCurrent()

        assertEquals(listOf("tok"), h.rejected)
        assertEquals(DownloadState.Queued, h.row("m1")!!.state)
        assertEquals(DownloadState.Queued, h.row("m2")!!.state)
        assertEquals(0, second.requestCount)
    }

    @Test
    fun unreachableServerHoldsTheQueueInsteadOfFailingIt() = runTest {
        val h = Harness(this, start = false)
        val range = h.serveMovie()
        val second = h.serve(movie("m2"), movieBytes)
        h.server.on("/Videos/m1/stream") { if (h.serverDown.value) throw IOException("network is down") else range.handle(this, it) }
        h.serverDown.value = true
        h.manager.requestItem("m1")
        h.manager.requestItem("m2")

        h.manager.start()
        advanceTimeBy(60_000) // well past the 2 + 10 + 30 s of retries
        runCurrent()

        val waiting = h.row("m1")!!
        assertEquals(DownloadState.Queued, waiting.state)
        assertEquals("Waiting for the server", waiting.error)
        assertEquals(DownloadState.Queued, h.row("m2")!!.state)
        assertEquals(0, second.requestCount, "the rest of the queue waits too")

        h.serverDown.value = false
        h.await("m2", DownloadState.Done)
        assertEquals(DownloadState.Done, h.row("m1")!!.state)
    }

    @Test
    fun signingOutWhileTheServerIsUnreachableKeepsTheRowQueued() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.server.on("/Videos/m1/stream") { throw IOException("network is down") }
        // The user signs out during the retries: the server check finds no session and says don't wait.
        h.serverWait = { h.session.value = null; false }

        h.manager.requestItem("m1")
        advanceTimeBy(60_000)
        runCurrent()

        val row = h.row("m1")!!
        assertEquals(DownloadState.Queued, row.state, "back in its owner's queue, not failed")
        assertNull(row.error)
    }

    @Test
    fun networkErrorRetriesThenFails() = runTest {
        val h = Harness(this)
        h.serveMovie()
        val attempts = mutableListOf<Long>()
        h.server.on("/Videos/m1/stream") {
            attempts += testScheduler.currentTime
            throw IOException("connection refused")
        }

        h.manager.requestItem("m1")
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Network error", failed.error)
        assertEquals(listOf(2_000L, 10_000L, 30_000L), attempts.zipWithNext { a, b -> b - a })
    }

    @Test
    fun a503FromTheStreamWhileTheServerAnswersRetriesThenFails() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        range.status = HttpStatusCode.ServiceUnavailable
        var serverChecks = 0
        h.serverWait = { serverChecks++; false } // the probe got an answer: the server is up

        h.manager.requestItem("m1")
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("The server answered 503", failed.error)
        assertEquals(4, range.requestCount, "the first try and three retries")
        assertEquals(1, serverChecks)
    }

    @Test
    fun a503FromAProxyInFrontOfADownServerHoldsTheQueueUntilItIsBack() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        h.server.on("/Videos/m1/stream") {
            if (h.serverDown.value) respond("", HttpStatusCode.ServiceUnavailable) else range.handle(this, it)
        }
        h.serverDown.value = true

        h.manager.requestItem("m1")
        advanceTimeBy(60_000)
        runCurrent()
        val waiting = h.row("m1")!!
        assertEquals(DownloadState.Queued, waiting.state)
        assertEquals("Waiting for the server", waiting.error)

        h.serverDown.value = false
        h.await("m1", DownloadState.Done)
    }

    @Test
    fun aCallTheEngineDropsIsRetriedNotLeftDownloading() = runTest {
        val h = Harness(this)
        h.serveMovie()
        val m1 = movie("m1", "Test Movie").copy(mediaSources = listOf(MediaSourceInfo("m1", "mkv", movieBytes.size.toLong())))
        var calls = 0
        h.server.on("/Users/u1/Items/m1") {
            // The engine gives up on the call while the download is still wanted (not a pause or delete).
            if (calls++ == 1) throw kotlinx.coroutines.CancellationException("the engine dropped the call")
            respond(ApiJson.encodeToString(BaseItemDto.serializer(), m1), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }

        h.manager.requestItem("m1") // the request's own lookup is the first call; the download's comes next
        val done = h.await("m1", DownloadState.Done)

        assertNull(done.error)
        assertTrue(calls >= 3, "the dropped lookup was tried again")
    }

    @Test
    fun retriesStartOverAfterProgress() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        var drops = 0
        h.server.on("/Videos/m1/stream") {
            // Every attempt delivers more bytes and then drops: four drops in a row still finish.
            range.dropAt = if (drops < 4) (drops + 1) * 40_000L else null
            drops++
            range.handle(this, it)
        }
        range.beforeDrop = { kotlinx.coroutines.delay(1_000) }

        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)

        assertEquals(5, range.requestCount)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun notFoundFailsImmediately() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { status = HttpStatusCode.NotFound }

        h.manager.requestItem("m1")
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Removed from the server", failed.error)
        assertEquals(1, range.requestCount)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun itemGoneFromServerFailsImmediately() = runTest {
        val h = Harness(this, start = false)
        val range = h.serveMovie()
        h.manager.requestItem("m1")
        h.server.json("/Users/u1/Items/m1", "", HttpStatusCode.NotFound)

        h.manager.start()
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Removed from the server", failed.error)
        assertEquals(0, range.requestCount)
    }

    @Test
    fun notEnoughSpace() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        h.free = movieBytes.size + 400L * 1024 * 1024 // under the 500 MB margin

        h.manager.requestItem("m1")
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Not enough space", failed.error)
        assertEquals(0, range.requestCount)
    }

    /** Serves m1's metadata with this size (null: none), whatever the stream really sends. */
    private fun Harness.metadataSize(size: Long?) {
        val m1 = movie("m1", "Test Movie").copy(mediaSources = listOf(MediaSourceInfo("m1", "mkv", size)))
        server.json("/Users/u1/Items/m1", ApiJson.encodeToString(BaseItemDto.serializer(), m1))
    }

    @Test
    fun aCompletePartFinishesWithoutRoomToSpare() = runTest {
        val h = Harness(this, start = false)
        val range = h.serveMovie()
        // Streamed in full before a pause or a quit, and only waiting for its rename; the disk filled up since.
        val part = dirs.partFile(owner, "m1", "mkv")
        SystemFileSystem.createDirectories(part.parent!!)
        SystemFileSystem.sink(part).buffered().use { it.write(movieBytes) }
        h.dao.upsert(downloadRow("m1", DownloadState.Queued, done = movieBytes.size.toLong(), total = movieBytes.size.toLong()))
        h.free = 400L * 1024 * 1024 // under the 500 MB margin, but nothing is left to write

        h.manager.start()
        h.await("m1", DownloadState.Done)

        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
        assertEquals(listOf<String?>("bytes=${movieBytes.size}-"), range.ranges, "asked only for what was left: nothing")
    }

    @Test
    fun aContainerWrittenDifferentlyKeepsThePartItNames() = runTest {
        val h = Harness(this, start = false)
        val range = h.serveMovie() // the server now says "mkv"
        val part = dirs.partFile(owner, "m1", "mkv")
        SystemFileSystem.createDirectories(part.parent!!)
        SystemFileSystem.sink(part).buffered().use { it.write(movieBytes.copyOf(100_000)) }
        // Stored as "MKV,webm": the same file name (media.mkv.part), so the part is still this file's.
        h.dao.upsert(downloadRow("m1", DownloadState.Queued, done = 100_000, total = movieBytes.size.toLong()).copy(container = "MKV,webm"))

        h.manager.start()
        h.await("m1", DownloadState.Done)

        assertEquals(listOf<String?>("bytes=100000-"), range.ranges, "resumed, not fetched again")
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun aServerIgnoringTheRangeCountsThePartItRewritesAsRoom() = runTest {
        val h = Harness(this, start = false)
        h.serveMovie().apply { ignoreRange = true } // answers 200 with the whole file: the part is rewritten from 0
        val part = dirs.partFile(owner, "m1", "mkv")
        SystemFileSystem.createDirectories(part.parent!!)
        SystemFileSystem.sink(part).buffered().use { it.write(movieBytes.copyOf(150_000)) }
        h.dao.upsert(downloadRow("m1", DownloadState.Queued, done = 150_000, total = movieBytes.size.toLong()))
        // 60 000 free beside the margin, plus the part's 150 000 once it is rewritten: room for all 200 000.
        h.free = DownloadManager.FREE_SPACE_MARGIN + 60_000

        h.manager.start()
        h.await("m1", DownloadState.Done)

        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun aServerIgnoringTheRangeIsCheckedForSpaceForTheWholeFile() = runTest {
        val h = Harness(this, start = false)
        val range = h.serveMovie().apply { ignoreRange = true } // answers 200 with the whole file
        val part = dirs.partFile(owner, "m1", "mkv")
        SystemFileSystem.createDirectories(part.parent!!)
        SystemFileSystem.sink(part).buffered().use { it.write(movieBytes.copyOf(150_000)) }
        // The row says 160 000 (10 000 left to resume); the server sends all of a file now 200 000 bytes.
        h.dao.upsert(downloadRow("m1", DownloadState.Queued, done = 150_000, total = 160_000))
        // Room for the 10 000 a resume needs, but not for 200 000, even with the part's 150 000 rewritten.
        h.free = DownloadManager.FREE_SPACE_MARGIN + 20_000

        h.manager.start()
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Not enough space", failed.error)
        assertEquals(1, range.requestCount)
        assertEquals(150_000L, SystemFileSystem.metadataOrNull(part)?.size, "the part keeps what it had")
    }

    @Test
    fun aStreamBiggerThanItsMetadataIsCheckedForSpaceOnceItSaysItsSize() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        h.metadataSize(1_000) // stale: the file was replaced by a bigger one
        h.free = DownloadManager.FREE_SPACE_MARGIN + 50_000 // room for 1 000 bytes, not for 200 000

        h.manager.requestItem("m1")
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Not enough space", failed.error)
        assertEquals(1, range.requestCount)
        assertEquals(0L, SystemFileSystem.metadataOrNull(dirs.partFile(owner, "m1", "mkv"))?.size ?: 0L, "nothing written")
    }

    @Test
    fun aStreamWithoutALengthStopsBeforeTheDiskFills() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { hideLength = true; chunkSize = 4_000; chunkDelayMs = 100 }
        h.metadataSize(null)
        h.manager.requestItem("m1")
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(DownloadState.Downloading, h.row("m1")!!.state)

        h.free = DownloadManager.FREE_SPACE_MARGIN / 4 // the download (or something else) is filling the disk
        val failed = h.await("m1", DownloadState.Failed)

        assertEquals("Not enough space", failed.error)
        assertTrue(range.requestCount >= 1)
        assertFalse(exists(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun cleanCloseBeforeTheEndResumes() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { shortBy = 50_000 }
        h.server.on("/Videos/m1/stream") { request ->
            range.handle(this, request).also { range.shortBy = 0 } // only the first body ends early
        }

        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)

        assertEquals(listOf(null, "bytes=150000-"), range.ranges)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun chunkedBodyLongerThanStaleMetadataCompletes() = runTest {
        val h = Harness(this)
        h.serveMovie().hideLength = true // chunked, no Content-Length
        h.server.json(
            "/Users/u1/Items/m1",
            ApiJson.encodeToString(
                BaseItemDto.serializer(),
                movie("m1", "Test Movie").copy(mediaSources = listOf(MediaSourceInfo("m1", "mkv", movieBytes.size - 1_000L))),
            ),
        )

        h.manager.requestItem("m1")
        val done = h.await("m1", DownloadState.Done)

        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
        assertEquals(movieBytes.size.toLong(), done.expectedBytes)
    }

    @Test
    fun failedResumesOnRetry() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { status = HttpStatusCode.NotFound }
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Failed)

        range.status = null
        h.manager.resume("m1")
        val done = h.await("m1", DownloadState.Done)

        assertNull(done.error)
    }

    @Test
    fun deleteRemovesFilesAndEmptyContainers() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeason("s1", "season-1")
        h.await("e1", DownloadState.Done)
        h.await("e2", DownloadState.Done)

        h.manager.delete("e1")

        assertFalse(exists(dirs.downloadDir(owner, "e1")))
        assertFalse(exists(dirs.imageFile(owner, "e1")))
        assertNull(h.row("e1"))
        assertEquals(setOf("s1", "season-1"), h.manager.containers().first().map { it.itemId }.toSet())
        assertTrue(exists(dirs.imageFile(owner, "s1")))

        h.manager.delete("e2")

        assertTrue(h.manager.containers().first().isEmpty())
        assertFalse(exists(dirs.imageFile(owner, "s1")))
        assertFalse(exists(dirs.imageFile(owner, "season-1")))
        assertFalse(exists(dirs.downloadDir(owner, "e2")))
    }

    @Test
    fun aSeasonPosterThatCantBeRemovedDoesntKeepTheShowsRowsOrFailTheDelete() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeason("s1", "season-1")
        h.await("e1", DownloadState.Done)
        h.await("e2", DownloadState.Done)
        h.manager.delete("e1")
        val stuck = java.io.File(dirs.imageFile(owner, "season-1").parent.toString())

        stuck.setWritable(false) // a poster Windows holds open
        val failure = try {
            runCatching { h.manager.delete("e2") }.exceptionOrNull()
        } finally {
            stuck.setWritable(true)
        }

        assertNull(failure, "the download itself is gone")
        assertNull(h.row("e2"))
        assertTrue(h.manager.containers().first().isEmpty(), "no series or season row left for nothing")
        assertFalse(exists(dirs.imageFile(owner, "s1")), "the other posters still go")
    }

    @Test
    fun deleteSeriesIsntStoppedByAPosterThatCantBeRemoved() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)
        val stuck = java.io.File(dirs.imageFile(owner, "season-1").parent.toString())

        stuck.setWritable(false)
        val failure = try {
            runCatching { h.manager.deleteSeries("s1") }.exceptionOrNull()
        } finally {
            stuck.setWritable(true)
        }

        assertNull(failure)
        assertTrue(h.manager.downloads().first().isEmpty())
        assertTrue(h.manager.containers().first().isEmpty())
        assertFalse(exists(dirs.imageFile(owner, "s1")))
        assertFalse(exists(dirs.imageFile(owner, "season-2")))
    }

    @Test
    fun aHeldPosterDoesntKeepADownloadWhoseFilesAreGone() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        val poster = java.io.File(dirs.imageFile(owner, "m1").parent.toString())

        poster.setWritable(false) // an image viewer on Windows holds the poster
        val failure = try {
            runCatching { h.manager.delete("m1") }.exceptionOrNull()
        } finally {
            poster.setWritable(true)
        }

        assertNull(failure)
        assertNull(h.row("m1"), "the download is gone, so is its row")
        assertFalse(exists(dirs.downloadDir(owner, "m1")))
    }

    @Test
    fun aDeleteThatCantRemoveTheFilesKeepsTheRow() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        val folder = java.io.File(dirs.downloadDir(owner, "m1").toString())

        folder.setWritable(false) // like a file the player or a virus scanner holds open
        val failure = try {
            runCatching { h.manager.delete("m1") }.exceptionOrNull()
        } finally {
            folder.setWritable(true)
        }

        assertNotNull(failure)
        val row = assertNotNull(h.row("m1"), "the row stays, so the files can still be deleted")
        assertEquals(DownloadState.Failed, row.state)
        assertEquals("Couldn't delete the files. Close what uses them and try again.", row.error)

        h.manager.resume("m1") // must not download the file the user wants gone
        runCurrent()
        assertEquals(DownloadState.Failed, h.row("m1")!!.state)
        assertEquals(1, h.ranges.getValue("m1").requestCount)

        h.manager.delete("m1")
        assertNull(h.row("m1"))
        assertFalse(exists(dirs.downloadDir(owner, "m1")))
        assertFalse(exists(dirs.imageFile(owner, "m1")))
    }

    @Test
    fun downloadingTheSeasonAgainLeavesAnEpisodeThatCouldntBeDeletedAlone() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeason("s1", "season-1")
        h.await("e2", DownloadState.Done)
        // The user deleted e1 but its files were held open: it is on its way out, not to be downloaded again.
        h.dao.updateState(owner.serverId, owner.userId, "e1", DownloadState.Failed, DownloadManager.CANT_DELETE)

        h.manager.requestSeason("s1", "season-1")
        runCurrent()

        val row = h.row("e1")!!
        assertEquals(DownloadState.Failed, row.state)
        assertEquals(DownloadManager.CANT_DELETE, row.error)
        assertEquals(1, h.ranges.getValue("e1").requestCount)
    }

    @Test
    fun deleteSeriesKeepsGoingPastAFileItCantRemove() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)
        val stuck = java.io.File(dirs.downloadDir(owner, "e1").toString())

        stuck.setWritable(false)
        val failure = try {
            runCatching { h.manager.deleteSeries("s1") }.exceptionOrNull()
        } finally {
            stuck.setWritable(true)
        }

        assertNotNull(failure, "one combined error")
        assertEquals(listOf("e1"), h.manager.downloads().first().map { it.itemId }, "the others are gone")
        assertFalse(exists(dirs.downloadDir(owner, "e2")))
        assertFalse(exists(dirs.downloadDir(owner, "e3")))
        assertEquals(setOf("s1", "season-1"), h.manager.containers().first().map { it.itemId }.toSet(), "rows e1 still needs")
    }

    @Test
    fun anAccountChangeDuringDeleteSeriesLeavesTheNewAccountsDownloadsAlone() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)
        val bob = testSession.copy(userId = "u2", userName = "bob", token = "tok2")
        for (id in listOf("e1", "e2", "e3")) {
            h.dao.upsert(downloadRow(id, DownloadState.Done, kind = "Episode", seriesId = "s1", seasonId = "season-1").copy(userId = "u2"))
        }
        // Alice signs out and bob signs in while her show is being deleted.
        h.dao.afterDelete = { h.session.value = bob }

        h.manager.deleteSeries("s1")

        assertEquals(listOf("e1", "e2", "e3"), listOf("e1", "e2", "e3").filter { h.dao.get("srv1", "u2", it) != null }, "bob's stay")
        assertTrue(listOf("e1", "e2", "e3").all { h.dao.get("srv1", "u1", it) == null }, "alice's are all gone")
        assertFalse(exists(dirs.downloadDir(owner, "e3")))
    }

    @Test
    fun anAccountChangeDuringABatchDeleteLeavesTheNewAccountsDownloadsAlone() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeason("s1", "season-1")
        h.await("e2", DownloadState.Done)
        val bob = testSession.copy(userId = "u2", userName = "bob", token = "tok2")
        for (id in listOf("e1", "e2")) {
            h.dao.upsert(downloadRow(id, DownloadState.Done, kind = "Episode", seriesId = "s1", seasonId = "season-1").copy(userId = "u2"))
        }
        h.dao.afterDelete = { h.session.value = bob } // alice signs out and bob signs in partway through

        // "Delete downloads" on a season, or a show's delete on the Downloads screen.
        DownloadActions(h.manager, backgroundScope).deleteAll(listOf("e1", "e2"))
        advanceTimeBy(1_000)
        runCurrent()

        assertNotNull(h.dao.get("srv1", "u2", "e1"), "bob's stay")
        assertNotNull(h.dao.get("srv1", "u2", "e2"), "bob's stay")
        assertNull(h.dao.get("srv1", "u1", "e1"))
        assertNull(h.dao.get("srv1", "u1", "e2"), "alice's are all gone")
        assertFalse(exists(dirs.downloadDir(owner, "e2")))
    }

    @Test
    fun deleteItemsKeepsGoingPastOneItCantRemoveAndCountsTheFailures() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)
        val stuck = java.io.File(dirs.downloadDir(owner, "e1").toString())

        stuck.setWritable(false)
        val failure = try {
            runCatching { h.manager.deleteItems(listOf("e1", "e2", "e3")) }.exceptionOrNull()
        } finally {
            stuck.setWritable(true)
        }

        val notDeleted = assertIs<DownloadsNotDeleted>(failure)
        assertEquals(1, notDeleted.failed)
        assertEquals(3, notDeleted.total)
        assertEquals(listOf("e1"), h.manager.downloads().first().map { it.itemId }, "the others are gone")
        assertFalse(exists(dirs.downloadDir(owner, "e3")))
    }

    @Test
    fun theButtonsCountWhatTheQueueDownloads() = runTest {
        val h = Harness(this, start = false)
        h.serveSeries()
        // Not Virtual but without a file, and Virtual (announced) with one: the queue takes neither.
        h.extraEpisodes += episode("e5", season = 2, number = 2).copy(locationType = "FileSystem")
        h.extraEpisodes += episode("e6", season = 2, number = 3).copy(
            locationType = "Virtual", mediaSources = listOf(MediaSourceInfo("e6", "mp4", 10)),
        )

        h.manager.requestSeries("s1")

        val queued = h.manager.downloads().first().map { it.itemId }.toSet()
        assertEquals(setOf("e1", "e2", "e3"), queued)
        assertEquals(queued, h.api.downloadableEpisodeIds("s1"), "else the button never reaches all downloaded")
    }

    @Test
    fun deleteSeriesRemovesEverything() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.requestSeries("s1")
        h.await("e3", DownloadState.Done)

        h.manager.deleteSeries("s1")

        assertTrue(h.manager.downloads().first().isEmpty())
        assertTrue(h.manager.containers().first().isEmpty())
        for (id in listOf("e1", "e2", "e3")) assertFalse(exists(dirs.downloadDir(owner, id)))
        assertFalse(exists(dirs.imageFile(owner, "s1")))
    }

    @Test
    fun deleteWhileDownloadingStopsAndRemoves() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { chunkDelayMs = 100 }
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()

        h.manager.delete("m1")
        advanceTimeBy(5_000)
        runCurrent()

        assertNull(h.row("m1"))
        assertFalse(exists(dirs.downloadDir(owner, "m1")))
        assertEquals(1, range.requestCount)
    }

    @Test
    fun missingFileIsNotLocal() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)

        SystemFileSystem.delete(dirs.mediaFile(owner, "m1", "mkv"))

        assertNull(h.manager.localMedia("m1"))
        val row = h.row("m1")!!
        assertEquals(DownloadState.Failed, row.state)
        assertEquals("File is missing", row.error)
    }

    @Test
    fun startMarksDoneRowsWithoutAFileAsFailed() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        SystemFileSystem.delete(dirs.mediaFile(owner, "m1", "mkv"))

        val restarted = Harness(this, start = false).apply { serveMovie() }
        restarted.dao.upsert(h.row("m1")!!) // the same row in the next run's database
        restarted.manager.start()
        runCurrent()

        val row = restarted.row("m1")!!
        assertEquals(DownloadState.Failed, row.state)
        assertEquals("File is missing", row.error)
    }

    @Test
    fun progressThrottled() = runTest {
        val h = Harness(this)
        h.serve(movie("m1"), ByteArray(200_000)).apply {
            chunkSize = 10_000
            chunkDelayMs = 50 // 20 chunks over 1 s
        }

        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)

        assertTrue(testScheduler.currentTime >= 1_000)
        assertTrue(h.dao.progressWrites in 1..3, "progress writes: ${h.dao.progressWrites}")
    }

    @Test
    fun signOutStopsTransfer() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { chunkDelayMs = 100 }
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()

        h.session.value = null
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(DownloadState.Queued, h.row("m1")!!.state)
        assertEquals(1, range.requestCount)
        val kept = SystemFileSystem.metadataOrNull(dirs.partFile(owner, "m1", "mkv"))!!.size
        assertTrue(kept > 0)

        h.session.value = testSession
        h.await("m1", DownloadState.Done)
        assertEquals("bytes=$kept-", range.ranges.last())
    }

    @Test
    fun otherUserDoesNotSeeDownloads() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)

        h.session.value = testSession.copy(userId = "u2", userName = "bob", token = "tok2")
        runCurrent()

        assertTrue(h.manager.downloads().first().isEmpty())
        assertNull(h.manager.observe("m1").first())
        assertNull(h.manager.localMedia("m1"))
        h.manager.delete("m1") // bob deleting "his" m1 must not touch alice's
        assertTrue(exists(dirs.mediaFile(owner, "m1", "mkv")))

        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        assertTrue(exists(dirs.mediaFile(Owner("srv1", "u2"), "m1", "mkv")))
        assertEquals(DownloadState.Done, h.row("m1")!!.state)
    }

    // --- downloadedEpisodes (the player's neighbours while offline) ----------------------------------

    private suspend fun Harness.downloadedSeries(): Harness {
        serveSeries()
        manager.requestSeries("s1")
        await("e1", DownloadState.Done)
        await("e2", DownloadState.Done)
        await("e3", DownloadState.Done)
        return this
    }

    @Test
    fun downloadedEpisodesListsTheFinishedOnesInPlayOrder() = runTest {
        val h = Harness(this).downloadedSeries()
        assertEquals(listOf("e1", "e2", "e3"), h.manager.downloadedEpisodes("s1").map { it.id })
        assertEquals(emptyList(), h.manager.downloadedEpisodes("other"))
    }

    @Test
    fun downloadedEpisodesLeavesOutWhatIsNotDone() = runTest {
        val h = Harness(this).downloadedSeries()
        h.dao.updateState(owner.serverId, owner.userId, "e2", DownloadState.Paused, null)
        assertEquals(listOf("e1", "e3"), h.manager.downloadedEpisodes("s1").map { it.id })
    }

    @Test
    fun downloadedEpisodesAreEpisodesOnly() = runTest {
        val h = Harness(this).downloadedSeries()
        h.dao.upsert(h.row("e2")!!.copy(kind = "Movie"))
        assertEquals(listOf("e1", "e3"), h.manager.downloadedEpisodes("s1").map { it.id })
    }

    @Test
    fun downloadedEpisodesNeedTheirFileOnDisk() = runTest {
        val h = Harness(this).downloadedSeries()
        SystemFileSystem.delete(dirs.mediaFile(owner, "e1", "mp4"))
        assertEquals(listOf("e2", "e3"), h.manager.downloadedEpisodes("s1").map { it.id })
    }

    @Test
    fun downloadedEpisodesAreTheCurrentUsersOnly() = runTest {
        val h = Harness(this).downloadedSeries()
        h.session.value = testSession.copy(userId = "u2", userName = "bob", token = "tok2")
        runCurrent()
        assertEquals(emptyList(), h.manager.downloadedEpisodes("s1"))
        h.session.value = null
        runCurrent()
        assertEquals(emptyList(), h.manager.downloadedEpisodes("s1"))
    }

    @Test
    fun downloadedEpisodesSkipMetadataThatCantBeRead() = runTest {
        val h = Harness(this).downloadedSeries()
        h.dao.upsert(h.row("e2")!!.copy(metadataJson = "{ not json"))
        assertEquals(listOf("e1", "e3"), h.manager.downloadedEpisodes("s1").map { it.id })
    }

    @Test
    fun partialFileNeverLocal() = runTest {
        val h = Harness(this)
        h.serveMovie().chunkDelayMs = 100
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()

        assertEquals(DownloadState.Downloading, h.row("m1")!!.state)
        assertNull(h.manager.localMedia("m1"))
        h.manager.pause("m1")
        assertNull(h.manager.localMedia("m1"))
        assertFalse(exists(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun staleSizeSurvivesADroppedConnection() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        // The library wasn't rescanned: the item says 5 000 bytes more than the stream has.
        h.server.json(
            "/Users/u1/Items/m1",
            ApiJson.encodeToString(
                BaseItemDto.serializer(),
                movie("m1", "Test Movie").copy(mediaSources = listOf(MediaSourceInfo("m1", "mkv", movieBytes.size + 5_000L))),
            ),
        )
        range.dropAt = 100_000
        range.beforeDrop = { kotlinx.coroutines.delay(1_000) } // let the client read what was sent
        h.server.on("/Videos/m1/stream") { request -> range.handle(this, request).also { range.dropAt = null } }

        h.manager.requestItem("m1")
        val done = h.await("m1", DownloadState.Done)

        assertEquals(listOf(null, "bytes=100000-"), range.ranges)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
        assertEquals(movieBytes.size.toLong(), done.expectedBytes)
    }

    @Test
    fun changedFileOnServerStartsOver() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { chunkDelayMs = 100 }
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()
        h.manager.pause("m1")

        val replaced = Random(99).nextBytes(150_000)
        range.content = replaced
        range.chunkDelayMs = 0
        h.server.json(
            "/Users/u1/Items/m1",
            ApiJson.encodeToString(
                BaseItemDto.serializer(),
                movie("m1", "Test Movie").copy(mediaSources = listOf(MediaSourceInfo("m1", "mkv", replaced.size.toLong()))),
            ),
        )
        h.manager.resume("m1")
        h.await("m1", DownloadState.Done)

        assertNull(range.ranges.last())
        assertContentEquals(replaced, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    // --- In the background ----------------------------------------------------------------------

    @Test
    fun heldTheQueueKeepsWhatArrivedAndGoesOnFromThere() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { chunkDelayMs = 100 }
        val part = dirs.partFile(owner, "m1", "mkv")
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()

        h.manager.hold(true)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(DownloadState.Queued, h.row("m1")!!.state)
        assertNull(h.row("m1")!!.error)
        val kept = SystemFileSystem.metadataOrNull(part)!!.size
        assertTrue(kept in 1 until movieBytes.size, "kept $kept")
        assertEquals(1, range.requestCount)

        h.manager.hold(false)
        h.await("m1", DownloadState.Done)
        assertEquals(listOf(null, "bytes=$kept-"), range.ranges)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun aRequestWhileHeldWaits() = runTest {
        val h = Harness(this)
        val range = h.serveMovie()
        h.manager.hold(true)
        h.manager.requestItem("m1")
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, range.requestCount)
        h.manager.hold(false)
        h.await("m1", DownloadState.Done)
    }

    @Test
    fun heldWhileItWaitsForTheServerItAsksAgainAtOnceWhenLetGo() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { status = HttpStatusCode.ServiceUnavailable }
        h.serverDown.value = true
        h.manager.requestItem("m1")
        withTimeout(600_000) { h.manager.status.first { it?.waitingForServer == true } }

        h.manager.hold(true)
        runCurrent()
        assertEquals(false, h.manager.status.first()?.waitingForServer)
        range.status = null
        h.manager.hold(false) // the server may still be thought to be down
        h.await("m1", DownloadState.Done)
    }

    @Test
    fun progressIsToldOnlyOnceSomethingArrives() = runTest {
        val h = Harness(this)
        val range = h.serveMovie().apply { status = HttpStatusCode.ServiceUnavailable }
        h.serverDown.value = true
        h.manager.requestItem("m1")
        withTimeout(600_000) { h.manager.status.first { it?.waitingForServer == true } }
        assertEquals(0, h.progressed) // it tried several times

        range.status = null
        h.serverDown.value = false
        h.await("m1", DownloadState.Done)
        assertEquals(1, h.progressed) // not at every buffer
    }

    @Test
    fun theStatusFollowsTheQueueFromThePressOfTheButtonToItsEnd() = runTest {
        val h = Harness(this)
        h.serveMovie().chunkDelayMs = 100
        val item = movie("m1", "Test Movie").copy(mediaSources = listOf(MediaSourceInfo("m1", "mkv", movieBytes.size.toLong())))
        h.server.on("/Users/u1/Items/m1") {
            delay(300) // the server takes a moment to say what it is
            respond(ApiJson.encodeToString(BaseItemDto.serializer(), item), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val seen = mutableListOf<DownloadStatus?>()
        backgroundScope.launch(h.dispatcher) { h.manager.status.collect { seen += it } }
        advanceTimeBy(2_000)
        assertEquals(listOf<DownloadStatus?>(null), seen)

        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        advanceTimeBy(2_000)

        assertEquals(DownloadStatus(null, "Downloads"), seen[1]) // before the server has said what it is
        assertEquals("Test Movie", seen[2]!!.title)
        val percents = seen.mapNotNull { it?.percent }
        assertTrue(percents.size > 1 && percents == percents.sorted(), "$percents")
        assertEquals(seen.lastIndex, seen.lastIndexOf(null)) // the end, and never before it
        assertEquals(1, seen.drop(1).count { it == null })
        assertEquals(listOf(DownloadEnded("m1", "Test Movie", null, null)), h.ended.toList())
    }

    @Test
    fun aRequestThatFailsLeavesNoStatus() = runTest {
        val h = Harness(this)
        val seen = mutableListOf<DownloadStatus?>()
        backgroundScope.launch(h.dispatcher) { h.manager.status.collect { seen += it } }
        runCurrent()
        assertTrue(runCatching { h.manager.requestItem("gone") }.isFailure)
        advanceTimeBy(2_000)
        assertNull(seen.last())
    }

    @Test
    fun aFailureIsToldOnceWithItsReasonButAPauseOrADeleteIsNoEnd() = runTest {
        val h = Harness(this)
        h.serveMovie().chunkDelayMs = 100
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        runCurrent()
        h.manager.pause("m1")
        h.manager.delete("m1")
        assertTrue(h.ended.isEmpty())

        h.free = 0
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Failed)
        assertEquals(listOf(DownloadEnded("m1", "Test Movie", null, "Not enough space")), h.ended.toList())
    }

    @Test
    fun cancelAllTakesWhatRunsOrWaitsAndLeavesTheRest() = runTest {
        val h = Harness(this)
        for (id in listOf("m1", "m2", "m3", "m4")) h.serve(movie(id), movieBytes).chunkDelayMs = 100
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        h.manager.requestItem("m2")
        advanceTimeBy(300)
        runCurrent()
        h.manager.pause("m2")
        h.manager.requestItem("m3")
        h.manager.requestItem("m4")
        advanceTimeBy(300)
        runCurrent()

        h.manager.cancelAll()

        assertEquals(DownloadState.Done, h.row("m1")!!.state)
        assertEquals(DownloadState.Paused, h.row("m2")!!.state)
        assertNull(h.row("m3"))
        assertNull(h.row("m4"))
        assertFalse(exists(dirs.downloadDir(owner, "m3")))
    }

    /** A transfer that is told what comes next, as the system's is. */
    private class AheadTransfer(private val real: FileTransfer) : FileTransfer by real {
        val prepared = mutableListOf<List<String>>()
        val files = mutableMapOf<String, NextFile>()
        override val runsAhead = true
        var turn: String? = null
        override suspend fun prepare(next: List<NextFile>, running: Path?) {
            turn = running?.parent?.name
            prepared += next.map { it.part.parent!!.name }
            next.forEach { files[it.part.parent!!.name] = it }
        }
    }

    @Test
    fun aTransferThatRunsAheadIsToldWhatComesNext() = runTest {
        lateinit var ahead: AheadTransfer
        lateinit var http: io.ktor.client.HttpClient
        val h = Harness(this, transfer = object : FileTransfer {
            // The harness makes the client; the transfer needs it only once it runs.
            override suspend fun run(url: String, headers: Map<String, String>, part: Path, expectedBytes: Long?, onTotal: suspend (Long, Long) -> Unit, onProgress: suspend (Long) -> Unit) =
                DownloadTransfer(http).run(url, headers, part, expectedBytes, onTotal, onProgress)
            override suspend fun kept(part: Path) = SystemFileSystem.metadataOrNull(part)?.size ?: 0L
        }.let { AheadTransfer(it).also { a -> ahead = a } })
        http = h.http
        val ids = listOf("m1", "m2", "m3")
        for (id in ids) h.serve(movie(id), movieBytes).chunkDelayMs = 100
        ids.forEach {
            h.manager.requestItem(it)
            runCurrent()
        }
        assertEquals(listOf("m2", "m3"), ahead.prepared.last())
        assertEquals("m1", ahead.turn)
        // As the download itself will ask for it.
        val next = ahead.files.getValue("m2")
        assertEquals(dirs.partFile(owner, "m2", "mkv").toString(), next.part.toString())
        assertTrue(next.headers.getValue(HttpHeaders.Authorization).contains("Token=\"tok\""))

        h.manager.pause("m2")
        assertEquals(listOf("m3"), ahead.prepared.last())
        h.manager.resume("m2")
        assertEquals(listOf("m2", "m3"), ahead.prepared.last())
        h.manager.delete("m3")
        assertEquals(listOf("m2"), ahead.prepared.last())

        h.await("m2", DownloadState.Downloading)
        runCurrent()
        assertEquals(emptyList(), ahead.prepared.last()) // the queue has gone on by itself
        assertEquals("m2", ahead.turn)
        h.await("m2", DownloadState.Done)
        runCurrent()
        assertNull(ahead.turn)
        val stream = h.server.requests.last { it.url.encodedPath == "/Videos/m2/stream" }
        assertEquals(stream.url.toString(), next.url)

        // Only what there is room for: nobody watches the disk while the app is away.
        h.manager.requestItem("m3")
        runCurrent()
        h.free = DownloadManager.FREE_SPACE_MARGIN + 1
        h.serve(movie("m4"), movieBytes)
        h.manager.requestItem("m4")
        assertEquals(emptyList(), ahead.prepared.last())

        h.session.value = null
        runCurrent()
        assertEquals(emptyList(), ahead.prepared.last())
    }

    /** The system's downloads, which come in when the test says so. */
    private class FakeSystemDownloads : SystemDownloads {
        val names = mutableMapOf<String, String>()
        val started = mutableListOf<String>()
        override var listener: SystemDownloadListener? = null
        override suspend fun running() = names.map { (name, key) -> SystemDownload(name, key, 0) }
        override fun start(name: String, key: String, url: String, headers: Map<String, String>, resumeData: ByteArray?) {
            names[name] = key
            started += name
        }
        override suspend fun stop(name: String): SystemResumeData? = null.also { names.remove(name) }
    }

    @Test
    fun aFileLostAheadOfItsTurnIsStartedAgain() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        for (id in listOf("m1", "m2")) h.serve(movie(id), movieBytes)
        for (id in listOf("m1", "m2")) h.manager.requestItem(id)
        runCurrent()
        val (name, key) = system.names.entries.first { "/m2/" in it.key }
        system.names.remove(name)
        system.listener!!.failed(name, key, "cancelled", noSpace = false, resume = null)
        advanceTimeBy(11_000)
        assertEquals(2, system.started.count { it == name })
    }

    @Test
    fun deletingAWholeQueueStartsNothingOfIt() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        val ids = (1..30).map { "m$it" }
        for (id in ids) {
            h.serve(movie(id), movieBytes)
            h.manager.requestItem(id)
            advanceTimeBy(1) // one after the other in the queue
        }
        runCurrent()
        assertEquals(11, system.started.size) // the running one, and those that may run ahead
        h.manager.cancelAll()
        runCurrent()
        assertEquals(11, system.started.size)
        assertTrue(system.names.isEmpty())
        assertNull(h.row("m30"))
    }

    @Test
    fun aLateCancelLeavesAFinishedDownload() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        h.manager.cancel("m1")
        assertEquals(DownloadState.Done, h.row("m1")!!.state)
        assertTrue(exists(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun aCancelWhileTheDownloadIsJustBeingFinishedLeavesIt() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.dao.doneWriteMs = 5_000
        h.manager.requestItem("m1")
        advanceTimeBy(2_000)
        assertTrue(exists(dirs.mediaFile(owner, "m1", "mkv")), "the file is here in full")
        assertEquals(DownloadState.Downloading, h.row("m1")!!.state)

        h.manager.cancel("m1")

        assertEquals(DownloadState.Done, h.row("m1")!!.state)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
    }

    @Test
    fun aCancelTakesAPausedAndAFailedDownloadToo() = runTest {
        val h = Harness(this)
        h.serveMovie().chunkDelayMs = 100
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        h.manager.pause("m1")
        assertTrue(exists(dirs.partFile(owner, "m1", "mkv")))
        h.serve(movie("m2"), movieBytes).status = HttpStatusCode.NotFound
        h.manager.requestItem("m2")
        h.await("m2", DownloadState.Failed)

        // Their buttons say "Cancel download" as well.
        for (id in listOf("m1", "m2")) {
            h.manager.cancel(id)
            assertNull(h.row(id))
            assertFalse(exists(dirs.downloadDir(owner, id)))
        }
    }

    @Test
    fun cancelAllLeavesADownloadThatFinishedSinceTheQueueWasRead() = runTest {
        val h = Harness(this)
        h.serveMovie().chunkDelayMs = 100
        h.serve(movie("m2"), movieBytes).chunkDelayMs = 100
        h.manager.requestItem("m1")
        advanceTimeBy(1)
        h.manager.requestItem("m2")
        advanceTimeBy(300)
        h.dao.afterActiveRead = {
            h.dao.afterActiveRead = {}
            h.await("m1", DownloadState.Done)
        }

        h.manager.cancelAll()

        assertEquals(DownloadState.Done, h.row("m1")!!.state)
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m1", "mkv")))
        assertNull(h.row("m2"))
        assertFalse(exists(dirs.downloadDir(owner, "m2")))
    }

    @Test
    fun aDownloadFoundFinishedOnceItsTransferHasStoppedStays() = runTest {
        val h = Harness(this)
        h.serveMovie().chunkDelayMs = 100
        h.manager.requestItem("m1")
        advanceTimeBy(300)
        h.dao.progressWriteMs = 5_000
        advanceTimeBy(1_000)
        assertTrue(h.dao.writingProgress, "the transfer is in a write that a cancel must wait for")

        val cancel = async { h.manager.cancel("m1") }
        runCurrent() // it has stopped the transfer and waits for its end
        h.dao.upsert(h.row("m1")!!.copy(state = DownloadState.Done))
        cancel.await()

        assertEquals(DownloadState.Done, h.row("m1")!!.state)
        assertTrue(exists(dirs.downloadDir(owner, "m1")))
        h.manager.delete("m1") // the user's own delete takes a finished one too
        assertNull(h.row("m1"))
        assertFalse(exists(dirs.downloadDir(owner, "m1")))
    }

    @Test
    fun cancelAllStopsTheRunningDownloadFirstAndStartsNoneOfTheOthers() = runTest {
        val h = Harness(this)
        // The running one is the last of them in every order the table may give.
        val ids = listOf("m9", "m1", "m2", "m3")
        for (id in ids) {
            h.serve(movie(id), movieBytes).chunkDelayMs = 100
            h.manager.requestItem(id)
            advanceTimeBy(1)
        }
        advanceTimeBy(300)
        val deleted = mutableListOf<String>()
        h.dao.afterDelete = { deleted += it }

        h.manager.cancelAll()
        advanceTimeBy(1_000)

        assertEquals("m9", deleted.first())
        assertEquals(ids.toSet(), deleted.toSet())
        assertEquals(listOf("m9"), h.streamRequests())
        h.manager.requestItem("m1") // and the queue goes on with what is asked for next
        h.await("m1", DownloadState.Done)
    }

    @Test
    fun anAccountChangeDuringCancelAllLeavesTheNewAccountsDownloadsAlone() = runTest {
        val h = Harness(this)
        h.manager.hold(true)
        for (id in listOf("m1", "m2")) {
            h.serve(movie(id), movieBytes)
            h.manager.requestItem(id)
            h.dao.upsert(downloadRow(id, DownloadState.Queued).copy(userId = "u2"))
        }
        // Alice signs out and bob signs in just as her queue has been read.
        h.dao.afterActiveRead = { h.session.value = testSession.copy(userId = "u2", userName = "bob", token = "tok2") }

        h.manager.cancelAll()

        for (id in listOf("m1", "m2")) {
            assertNotNull(h.dao.get("srv1", "u2", id), "bob's stay")
            assertNull(h.dao.get("srv1", "u1", id), "alice's are gone")
        }
    }

    @Test
    fun theStatusNamesTheShowOfAnEpisode() = runTest {
        val h = Harness(this)
        h.serveSeries()
        h.manager.hold(true)
        h.manager.requestSeason("s1", "season-1")
        val status = h.manager.status.first { it?.itemId != null }!!
        assertEquals("S1:E1 · Episode e1", status.title)
        assertEquals("Starting · 1 more waiting · Test Show", status.text)
    }

    @Test
    fun whatTheRunningFileStillNeedsIsNotGivenToTheNext() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        for (id in listOf("m1", "m2")) h.serve(movie(id), movieBytes)
        h.free = DownloadManager.FREE_SPACE_MARGIN + movieBytes.size * 3 / 2
        h.manager.requestItem("m1")
        runCurrent()
        h.manager.requestItem("m2")
        runCurrent()
        assertEquals(1, system.names.size)
    }

    @Test
    fun filesTheSystemFetchedAheadNeedNoMoreRoom() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        val ids = listOf("m1", "m2", "m3")
        for (id in ids) h.serve(movie(id), movieBytes)
        h.free = DownloadManager.FREE_SPACE_MARGIN + 3 * movieBytes.size
        ids.forEach { h.manager.requestItem(it) }
        runCurrent()
        assertEquals(3, system.names.size)

        // All of them came in while the app was suspended, and have taken their room.
        h.free = DownloadManager.FREE_SPACE_MARGIN
        for ((name, key) in system.names.toMap()) {
            system.names.remove(name)
            val temp = Path(root, "temp").also { file -> SystemFileSystem.sink(file).buffered().use { it.write(movieBytes) } }
            system.listener!!.finished(name, key, temp, SystemAnswer(200, movieBytes.size.toLong(), null))
        }
        ids.forEach { h.await(it, DownloadState.Done) }
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m3", "mkv")))
    }

    @Test
    fun filesTheSystemFetchedAreFinishedAndPlayableWithoutTheServer() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        val ids = listOf("m1", "m2", "m3")
        for (id in ids) {
            h.serve(movie(id), movieBytes)
            h.manager.requestItem(id)
            advanceTimeBy(1)
        }
        runCurrent()
        // The phone leaves the server's network while the app is suspended, with two of them in.
        for (id in ids) h.server.on("/Users/u1/Items/$id") { throw IOException("no route") }
        h.serverDown.value = true
        for (id in listOf("m1", "m2")) {
            val (name, key) = system.names.entries.first { "/$id/" in it.key }.toPair()
            system.names.remove(name)
            val temp = Path(root, "temp").also { file -> SystemFileSystem.sink(file).buffered().use { it.write(movieBytes) } }
            system.listener!!.finished(name, key, temp, SystemAnswer(200, movieBytes.size.toLong(), null))
        }
        h.await("m2", DownloadState.Done)
        assertNotNull(h.manager.localMedia("m2"))
        assertContentEquals(movieBytes, read(dirs.mediaFile(owner, "m2", "mkv")))
        withTimeout(600_000) { h.manager.status.first { it?.waitingForServer == true } }
        assertEquals(DownloadState.Queued, h.row("m3")!!.state)
    }

    @Test
    fun filesThatAreHereDontWaitForASilentServerOrForOneThatIsNot() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        val ids = listOf("m1", "m2", "m3")
        for (id in ids) {
            h.serve(movie(id), movieBytes)
            h.manager.requestItem(id)
            advanceTimeBy(1)
        }
        runCurrent()
        h.serverDown.value = true
        // The server's address swallows every call. m2 and m3 are in; m1, whose turn it was, has just failed.
        for (id in ids) h.server.on("/Users/u1/Items/$id") { delay(30_000); throw IOException("timed out") }
        for (id in listOf("m2", "m3", "m1")) {
            val (name, key) = system.names.entries.first { "/$id/" in it.key }.toPair()
            system.names.remove(name)
            if (id == "m1") {
                system.listener!!.failed(name, key, "lost", noSpace = false, resume = null)
                continue
            }
            val temp = Path(root, "temp").also { file -> SystemFileSystem.sink(file).buffered().use { it.write(movieBytes) } }
            system.listener!!.finished(name, key, temp, SystemAnswer(200, movieBytes.size.toLong(), null))
        }
        h.await("m3", DownloadState.Done)
        assertEquals(DownloadState.Done, h.row("m2")!!.state)
        assertTrue(h.row("m1")!!.state in setOf(DownloadState.Queued, DownloadState.Downloading)) // it goes on waiting
    }

    @Test
    fun aFileFinishedWithoutTheServerHasItsPosterSubtitlesAndSegments() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        h.serve(movie("m0"), movieBytes)
        h.serveMovie()
        h.serveSegments("m1", intro)
        for (id in listOf("m0", "m1")) {
            h.manager.requestItem(id)
            advanceTimeBy(100)
        }
        runCurrent()
        assertNotNull(h.manager.localImage("m0")) // also of the one that is running
        for (path in listOf("/Users/u1/Items/m0", "/Users/u1/Items/m1", "/Items/m1/Images/Primary", "/Videos/m1/m1/Subtitles/2/Stream.srt", "/MediaSegments/m1")) {
            h.server.on(path) { throw IOException("no route") }
        }
        h.serverDown.value = true
        val (name, key) = system.names.entries.first { "/m1/" in it.key }.toPair()
        system.names.remove(name)
        val temp = Path(root, "temp").also { file -> SystemFileSystem.sink(file).buffered().use { it.write(movieBytes) } }
        system.listener!!.finished(name, key, temp, SystemAnswer(200, movieBytes.size.toLong(), null))
        val (first, firstKey) = system.names.entries.single().toPair()
        system.names.remove(first)
        system.listener!!.failed(first, firstKey, "lost", noSpace = false, resume = null)
        h.await("m1", DownloadState.Done)
        assertEquals(listOf(2), h.manager.localMedia("m1")!!.subtitles.map { it.index })
        assertEquals(listOf(intro), h.manager.localMedia("m1")!!.segments)
        assertNotNull(h.manager.localImage("m1"))
    }

    @Test
    fun aDeleteWhilePostersAreFetchedAheadLeavesNothing() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        h.serve(movie("m0"), movieBytes)
        h.serveMovie()
        h.server.on("/Items/m1/Images/Primary") {
            delay(1_000)
            respond(byteArrayOf(1), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
        }
        for (id in listOf("m0", "m1")) {
            h.manager.requestItem(id)
            advanceTimeBy(100)
        }
        h.manager.delete("m1")
        advanceTimeBy(5_000)
        assertFalse(exists(dirs.downloadDir(owner, "m1")))
        assertFalse(exists(dirs.imageFile(owner, "m1")))
    }

    @Test
    fun aBatchDeleteWhilePostersAreFetchedAheadLeavesNothing() = runTest {
        val system = FakeSystemDownloads()
        val h = Harness(this, transfer = SystemFileTransfer(system, dirs.downloadsRoot))
        h.serve(movie("m0"), movieBytes)
        h.serveMovie()
        h.serve(movie("m2"), movieBytes)
        h.server.on("/Items/m1/Images/Primary") {
            delay(1_000)
            respond(byteArrayOf(1), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
        }
        for (id in listOf("m0", "m1", "m2")) {
            h.manager.requestItem(id)
            advanceTimeBy(100)
        }
        h.dao.deleteMs = 5_000 // m1 is gone while the batch still has m2 to delete
        h.manager.deleteItems(listOf("m1", "m2"))
        advanceTimeBy(5_000)
        assertNull(h.row("m1"))
        assertFalse(exists(dirs.downloadDir(owner, "m1")))
        assertFalse(exists(dirs.imageFile(owner, "m1")))
    }

    /** With m0 running, and m1 and m2 queued behind it; [ahead] as with the system's transfer. */
    private suspend fun TestScope.threeQueued(ahead: Boolean): Harness {
        lateinit var http: io.ktor.client.HttpClient
        val real = object : FileTransfer {
            // The harness makes the client; the transfer needs it only once it runs.
            override suspend fun run(url: String, headers: Map<String, String>, part: Path, expectedBytes: Long?, onTotal: suspend (Long, Long) -> Unit, onProgress: suspend (Long) -> Unit) =
                DownloadTransfer(http).run(url, headers, part, expectedBytes, onTotal, onProgress)
            override suspend fun kept(part: Path) = SystemFileSystem.metadataOrNull(part)?.size ?: 0L
        }
        val h = Harness(this, transfer = if (ahead) AheadTransfer(real) else real)
        http = h.http
        for (id in listOf("m0", "m1", "m2")) {
            h.serve(movie(id), movieBytes).chunkDelayMs = 100
            h.manager.requestItem(id)
            advanceTimeBy(1)
        }
        advanceTimeBy(300)
        assertEquals(DownloadState.Downloading, h.row("m0")!!.state)
        return h
    }

    private suspend fun TestScope.goesOnAfterAFailedDelete(ahead: Boolean) {
        val h = threeQueued(ahead)
        val stuck = java.io.File(dirs.downloadDir(owner, "m1").toString()).apply { mkdirs(); resolve("held").writeText("x") }
        stuck.setWritable(false)
        val failure = try {
            runCatching { h.manager.deleteItems(listOf("m0", "m1")) }.exceptionOrNull()
        } finally {
            stuck.setWritable(true)
        }
        assertEquals(1, assertIs<DownloadsNotDeleted>(failure).failed)
        h.await("m2", DownloadState.Done)
        assertNull(h.row("m0"))
        assertEquals(DownloadManager.CANT_DELETE, h.row("m1")!!.error)
    }

    @Test
    fun theQueueGoesOnAfterABatchInWhichADeleteFails() = runTest { goesOnAfterAFailedDelete(ahead = false) }

    @Test
    fun aQueueFetchedAheadGoesOnAfterABatchInWhichADeleteFails() = runTest { goesOnAfterAFailedDelete(ahead = true) }

    private suspend fun TestScope.goesOnAfterACancelledBatch(ahead: Boolean) {
        val h = threeQueued(ahead)
        h.dao.progressWriteMs = 5_000
        advanceTimeBy(1_000)
        assertTrue(h.dao.writingProgress, "the transfer is in a write that a delete must wait for")
        val batch = launch { h.manager.deleteItems(listOf("m0", "m1")) }
        runCurrent() // it waits for m0's transfer to stop, with m1 still to come
        batch.cancel()
        batch.join()
        h.dao.progressWriteMs = 0

        h.await("m2", DownloadState.Done)
        assertNull(h.row("m0"))
        assertEquals(DownloadState.Done, h.row("m1")!!.state) // its delete never began
    }

    @Test
    fun theQueueGoesOnAfterABatchDeleteIsCancelledMidway() = runTest { goesOnAfterACancelledBatch(ahead = false) }

    @Test
    fun aQueueFetchedAheadGoesOnAfterABatchDeleteIsCancelledMidway() = runTest { goesOnAfterACancelledBatch(ahead = true) }

    private val intro = MediaSegmentDto("Intro", 10_000_000, 400_000_000)

    private fun Harness.serveSegments(id: String, vararg segments: MediaSegmentDto) =
        server.json("/MediaSegments/$id", """{"Items":[${segments.joinToString { """{"Type":"${it.type}","StartTicks":${it.startTicks},"EndTicks":${it.endTicks}}""" }}]}""")

    @Test
    fun aDownloadKeepsItsSegments() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.serveSegments("m1", intro)
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        assertEquals(listOf(intro), assertNotNull(h.manager.localMedia("m1")).segments)
    }

    @Test
    fun aDownloadIsDoneWithoutSegmentsWhenTheServerHasNoSuchCallOrDoesNotAnswer() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        h.await("m1", DownloadState.Done)
        assertEquals(emptyList(), assertNotNull(h.manager.localMedia("m1")).segments)
        h.serve(movie("m2"), movieBytes)
        h.server.on("/MediaSegments/m2") {
            delay(3_600_000)
            respond("", HttpStatusCode.OK)
        }
        h.manager.requestItem("m2")
        h.await("m2", DownloadState.Done)
        assertTrue(testScheduler.currentTime < 60_000, "waited ${testScheduler.currentTime} ms")
    }

    @Test
    fun anOlderDownloadGetsItsSegmentsWhenItIsPlayedAndKeepsThemWithoutTheServer() = runTest {
        val h = Harness(this)
        h.serveMovie()
        h.manager.requestItem("m1")
        val before = h.await("m1", DownloadState.Done)
        h.serveSegments("m1", intro)
        assertEquals(listOf(intro), h.manager.refreshSegments("m1"))
        assertEquals(listOf(intro), h.manager.localMedia("m1")!!.segments)
        val after = h.row("m1")!!
        assertEquals(before.copy(metadataJson = after.metadataJson), after) // and nothing else has changed
        assertEquals("Test Movie", h.manager.localMedia("m1")!!.item.name)

        h.server.json("/MediaSegments/m1", "", HttpStatusCode.ServiceUnavailable)
        assertFailsWith<ApiException> { h.manager.refreshSegments("m1") }
        assertEquals(listOf(intro), h.manager.localMedia("m1")!!.segments)

        val credits = MediaSegmentDto("Outro", 500_000_000, 600_000_000)
        h.serveSegments("m1", intro, credits) // the server has found more since
        h.manager.refreshSegments("m1")
        assertEquals(listOf(intro, credits), h.manager.localMedia("m1")!!.segments)
    }

    @Test
    fun aDownloadThatGoesOnWhenTheServerGivesNoSegmentsKeepsThoseItHad() = runTest {
        val h = Harness(this)
        h.serveMovie().chunkDelayMs = 100
        h.serveSegments("m1", intro)
        h.manager.requestItem("m1")
        advanceTimeBy(500)
        h.manager.pause("m1")
        h.server.json("/MediaSegments/m1", "", HttpStatusCode.ServiceUnavailable)
        h.manager.resume("m1")
        h.await("m1", DownloadState.Done)
        assertEquals(listOf(intro), h.manager.localMedia("m1")!!.segments)
    }
}

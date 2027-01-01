package dev.jellyfinrust.client.playback

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.PlaybackReport
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.data.Connectivity
import dev.jellyfinrust.client.data.credentials
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.inMemoryDb
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.testSession
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackReporterTest {
    private val server = reportServer()

    private fun reportServer(dispatcher: CoroutineDispatcher? = null) = MockServer(dispatcher).apply {
        for (path in listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped")) {
            on(path) { respond("", HttpStatusCode.NoContent) }
        }
    }
    private val db = inMemoryDb()
    private val positions = db.playbackPositionDao()
    private var now = 1_000L
    private val item = movie("m1", runtime = 6_000_000_000) // 10 minutes

    private var credentialsFail = false

    /** [online] is what the server probe finds: true, false, or null for nothing to check (signed out). */
    private val changes = WatchStateChanges()

    private fun TestScope.reporter(
        online: Boolean? = true,
        queue: ReportQueue = ReportQueue(backgroundScope),
        server: MockServer = this@PlaybackReporterTest.server,
    ): PlaybackReporter {
        val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Mac", "d")) {
            check(!credentialsFail) { "unexpected failure" }
            testSession.credentials()
        }
        probeResult = online
        connectivity = Connectivity(backgroundScope, probe = { probes++; probeResult }, appVisible = appVisible)
        connectivity.start()
        runCurrent()
        return PlaybackReporter(api, positions, connectivity, { testSession }, { now }, queue, changes)
    }

    private lateinit var connectivity: Connectivity
    private var probeResult: Boolean? = true
    private var probes = 0
    private val appVisible = MutableStateFlow(true)

    private fun reports(path: String): List<PlaybackReport> = server.requests
        .filter { it.url.encodedPath == path }
        .map { ApiJson.decodeFromString(PlaybackReport.serializer(), (it.body as TextContent).text) }

    /** Waits (in real time) until a request to [path] has reached the server. */
    private suspend fun awaitRequest(path: String) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (server.requests.none { it.url.encodedPath == path }) delay(5) }
    }

    private suspend fun stored() = positions.get(testSession.serverId, testSession.userId, "m1")

    @Test
    fun playingRecordsWhatsWatchStateChanges() = runTest {
        val r = reporter()
        val mark = changes.mark()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        assertEquals(setOf("m1"), changes.changedSince(mark))
        val next = changes.mark()
        // An episode changes its series too: a TV library shows series posters with unplayed counts.
        r.begin(episode("e1", seriesId = "s1"), "ms2", storeLocally = false, startPositionMs = 0)
        assertEquals(setOf("e1", "s1"), changes.changedSince(next))
    }

    @Test
    fun theEndOfAPlaybackRecordsTheChangeAgain() = runTest {
        // A screen that loaded something while it played has only the watch state of that moment.
        val r = reporter()
        r.begin(episode("e1", seriesId = "s1"), "ms1", storeLocally = false, startPositionMs = 0)
        val during = changes.mark()
        r.progress(10_000, 600_000, paused = false)
        assertEquals(emptySet(), changes.changedSince(during))
        r.end(20_000, 600_000, ended = false)
        assertEquals(setOf("e1", "s1"), changes.changedSince(during))
        val after = changes.mark()
        r.end(20_000, 600_000, ended = false) // nothing plays any more
        assertEquals(emptySet(), changes.changedSince(after))
    }

    @Test
    fun theStartReportCarriesWherePlaybackStarts() = runTest {
        // A server's idle-session cleanup may store the start report's position if nothing follows.
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 751_000)
        r.flush()
        assertEquals(7_510_000_000, reports("/Sessions/Playing").single().positionTicks)
    }

    @Test
    fun reportsStartProgressStop() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        r.flush() // reports come 10 s apart
        r.progress(20_000, 600_000, paused = true)
        r.flush()
        r.end(30_000, 600_000, ended = false)
        r.flush()
        assertEquals(
            listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped"),
            server.requests.map { it.url.encodedPath },
        )
        val start = reports("/Sessions/Playing").single()
        val progress = reports("/Sessions/Playing/Progress")
        val stop = reports("/Sessions/Playing/Stopped").single()
        assertEquals("m1", stop.itemId)
        assertEquals("ms1", stop.mediaSourceId)
        assertEquals(300_000_000, stop.positionTicks)
        assertEquals(listOf(100_000_000L, 200_000_000L), progress.map { it.positionTicks })
        assertEquals(listOf(false, true), progress.map { it.isPaused })
        // rust-impl stops the HLS session named in a Start or Progress report (as jf-web only names it when it stops).
        assertTrue((listOf(start) + progress).all { it.playSessionId == null })
        assertTrue(!stop.playSessionId.isNullOrEmpty())
    }

    @Test
    fun everyReportNamesTheWayItPlaysAndTheServersPlaySession() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0, playMethod = PlayMethod.Transcode, playSessionId = "server-session")
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        r.end(20_000, 600_000, ended = false)
        r.flush()
        val all = reports("/Sessions/Playing") + reports("/Sessions/Playing/Progress") + reports("/Sessions/Playing/Stopped")
        assertEquals(3, all.size)
        assertEquals(setOf("Transcode"), all.map { it.playMethod }.toSet())
        // Only the stop names the play session: the server ends a transcode on it, and a progress report must not.
        assertEquals(listOf(null, null, "server-session"), all.map { it.playSessionId })
    }

    @Test
    fun withoutAServerSessionTheReporterMakesOneAndDirectPlayIsTheDefault() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.flush()
        val start = reports("/Sessions/Playing").single()
        assertEquals("DirectPlay", start.playMethod)
        assertNull(start.playSessionId)
    }

    @Test
    fun aDirectStreamIsReportedAsOne() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0, playMethod = PlayMethod.DirectStream)
        r.flush()
        assertEquals("DirectStream", reports("/Sessions/Playing").single().playMethod)
    }

    @Test
    fun reportsFromOnePlayerAndTheNextStayInOrder() = runTest {
        val completed = mutableListOf<String>()
        val stopMayFinish = CompletableDeferred<Unit>()
        server.on("/Sessions/Playing") { synchronized(completed) { completed += "start" }; respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") {
            stopMayFinish.await() // a slow network
            synchronized(completed) { completed += "stop" }
            respond("", HttpStatusCode.NoContent)
        }
        val queue = ReportQueue(backgroundScope)
        val first = reporter(queue = queue)
        first.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        first.end(30_000, 600_000, ended = false)
        val second = reporter(queue = queue) // the user pressed Play again at once
        second.begin(movie("m2"), "ms2", storeLocally = false, startPositionMs = 0)
        runCurrent()
        stopMayFinish.complete(Unit)
        second.flush()
        assertEquals(listOf("start", "stop", "start"), completed)
    }

    @Test
    fun progressReportsDontPileUpBehindAStalledServer() = runTest {
        val firstProgressMayFinish = CompletableDeferred<Unit>()
        var progressCalls = 0
        server.on("/Sessions/Playing/Progress") {
            if (++progressCalls == 1) firstProgressMayFinish.await() // the server accepts, then stalls
            respond("", HttpStatusCode.NoContent)
        }
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.progress(0, 600_000, paused = false)
        awaitRequest("/Sessions/Playing/Progress") // the first progress report is stuck in flight
        repeat(39) { r.progress((it + 1) * 10_000L, 600_000, paused = false) } // ten minutes of reports
        r.end(400_000, 600_000, ended = false)
        firstProgressMayFinish.complete(Unit)
        r.flush()
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped"), server.requests.map { it.url.encodedPath })
        assertEquals(4_000_000_000, reports("/Sessions/Playing/Stopped").single().positionTicks)
    }

    @Test
    fun aServerThatNeverAnswersCantHoldUpTheStopReport() = runTest {
        // The engine on the test's clock: the report's timeout passes in virtual time.
        val server = reportServer(StandardTestDispatcher(testScheduler))
        server.on("/Sessions/Playing/Progress") { awaitCancellation() }
        val r = reporter(server = server)
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        runCurrent() // in flight, and the server will never answer
        assertEquals(1, server.requests.count { it.url.encodedPath == "/Sessions/Playing/Progress" })
        r.end(20_000, 600_000, ended = false)
        val before = testScheduler.currentTime
        // The report's own timeout must end the stalled request.
        withTimeout(10_000) { r.flush() }
        assertEquals(JellyfinApi.REPORT_TIMEOUT_MS, testScheduler.currentTime - before)
        assertEquals(1, server.requests.count { it.url.encodedPath == "/Sessions/Playing/Stopped" })
    }

    @Test
    fun eachPlaybackHasItsOwnSessionId() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.end(1_000, 600_000, ended = false)
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.flush()
        r.end(1_000, 600_000, ended = false)
        r.flush()
        val (first, second) = reports("/Sessions/Playing/Stopped")
        assertNotEquals(first.playSessionId, second.playSessionId)
    }

    @Test
    fun reportsGoOutEvenWhileConnectivityStillSaysOffline() = runTest {
        // The stream doesn't go through Connectivity, so it can read Offline for a while after the server is back.
        val r = reporter(online = false)
        assertEquals(ConnectionState.Offline, connectivity.state.value)
        probeResult = true // the server is back; Connectivity hasn't probed again yet
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.end(30_000, 600_000, ended = false)
        r.flush()
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Stopped"), server.requests.map { it.url.encodedPath })
        assertEquals(ConnectionState.Online, connectivity.state.value) // a report that went through says so
    }

    @Test
    fun anUnreachableServerStillLeavesTheLocalCopy() = runTest {
        for (path in listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped")) {
            server.on(path) { throw IOException("unreachable") }
        }
        val r = reporter(online = false)
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        now = 5_000
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        val row = assertNotNull(stored())
        assertEquals(100_000_000, row.positionTicks)
        assertFalse(row.synced) // for the progress sync to send later
        assertFalse(row.played)
        assertEquals(5_000, row.updatedAt)
        now = 9_000
        r.end(30_000, 600_000, ended = false)
        r.flush()
        assertEquals(300_000_000, stored()!!.positionTicks)
        assertEquals(9_000, stored()!!.updatedAt)
        assertFalse(stored()!!.synced)
    }

    private val paths = listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped")

    @Test
    fun aDownloadPlayingOfflineInTheBackgroundLeavesTheNetworkAlone() = runTest {
        for (path in paths) server.on(path) { throw IOException("unreachable") }
        appVisible.value = false
        val r = reporter(online = false)
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        r.flush()
        runCurrent()
        val (requested, probed) = server.requests.size to probes
        val from = testScheduler.currentTime
        for (i in 1..20) { // 200 s, a report every 10 s as the player makes them
            testScheduler.advanceTimeBy(10_000)
            now += 10_000
            r.progress(i * 10_000L, 600_000, paused = false)
            r.flush()
            runCurrent()
            assertEquals(i * 100_000_000L, stored()!!.positionTicks)
            assertFalse(stored()!!.synced)
        }
        assertEquals(requested, server.requests.size)
        // Only the probes that are due: time also goes by while the database works.
        assertTrue(probes - probed <= (testScheduler.currentTime - from) / Connectivity.BACKGROUND_RETRY_INTERVAL_MS + 1)

        // The stop is tried, and kept for the progress sync.
        r.end(205_000, 600_000, ended = false)
        r.flush()
        assertTrue(server.requests.size > requested)
        assertEquals(2_050_000_000, stored()!!.positionTicks)
        assertFalse(stored()!!.synced)
    }

    @Test
    fun onceTheServerIsFoundAgainInTheBackgroundItGetsTheStartAndThePosition() = runTest {
        for (path in paths) server.on(path) { throw IOException("unreachable") }
        appVisible.value = false
        val r = reporter(online = false)
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        for (path in paths) server.on(path) { respond("", HttpStatusCode.NoContent) }
        probeResult = true
        testScheduler.advanceTimeBy(Connectivity.BACKGROUND_RETRY_INTERVAL_MS + 1)
        assertEquals(ConnectionState.Online, connectivity.state.value)
        val before = server.requests.size
        r.progress(310_000, 600_000, paused = false)
        r.flush()
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress"), server.requests.drop(before).map { it.url.encodedPath })
        assertTrue(stored()!!.synced)
    }

    @Test
    fun aStreamIsReportedWhateverConnectivitySays() = runTest {
        appVisible.value = false
        val r = reporter(online = false)
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.flush()
        probeResult = false
        connectivity.check() // Offline again, though the stream plays
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        assertEquals(1, reports("/Sessions/Playing/Progress").size)
    }

    @Test
    fun aDownloadPlayingOfflineOnScreenIsReportedEveryTime() = runTest {
        for (path in paths) server.on(path) { throw IOException("unreachable") }
        val r = reporter(online = false)
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        assertTrue(server.requests.any { it.url.encodedPath == "/Sessions/Playing/Progress" } || server.requests.count { it.url.encodedPath == "/Sessions/Playing" } > 1)
    }

    @Test
    fun reportsStillGoOutWhenConnectivityIsUnknown() = runTest {
        val r = reporter(online = null) // signing out leaves nothing to probe: Unknown, not Offline
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.end(30_000, 600_000, ended = false)
        r.flush()
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Stopped"), server.requests.map { it.url.encodedPath })
    }

    @Test
    fun serverSuccessMarksSynced() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        assertTrue(stored()!!.synced)
    }

    @Test
    fun serverFailureLeavesUnsynced() = runTest {
        server.on("/Sessions/Playing/Progress") { respond("", HttpStatusCode.InternalServerError) }
        val r = reporter()
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        assertFalse(stored()!!.synced)
        assertEquals(100_000_000, stored()!!.positionTicks)
        r.end(20_000, 600_000, ended = false) // the stop report works
        r.flush()
        assertTrue(stored()!!.synced)
    }

    @Test
    fun aReportThatThrowsIsSwallowedAndTheLocalCopyStillStored() = runTest {
        var throwing = false
        server.on("/Sessions/Playing/Progress") {
            check(!throwing) { "the connection broke" }
            respond("", HttpStatusCode.NoContent)
        }
        val r = reporter()
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        throwing = true
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        val row = assertNotNull(stored())
        assertEquals(100_000_000, row.positionTicks)
        assertFalse(row.synced)
        r.end(20_000, 600_000, ended = false) // later reports still go out
        r.flush()
        assertTrue(stored()!!.synced)
    }

    @Test
    fun reportsGoOutAsTheSessionThePlaybackStartedIn() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        credentialsFail = true // the session was cleared by a sign-out meanwhile
        r.end(30_000, 600_000, ended = false)
        r.flush()
        assertEquals(300_000_000, reports("/Sessions/Playing/Stopped").single().positionTicks)
    }

    @Test
    fun ninetyPercentIsPlayedAndStartsOverNextTime() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        r.progress(539_999, 600_000, paused = false)
        r.flush()
        assertFalse(stored()!!.played)
        assertEquals(5_399_990_000, stored()!!.positionTicks)
        r.end(540_000, 600_000, ended = false)
        r.flush()
        assertTrue(stored()!!.played)
        assertEquals(0, stored()!!.positionTicks) // as the server resets it when it marks the item played
        // The server still hears where playback stopped, so it can apply its own threshold.
        assertEquals(5_400_000_000, reports("/Sessions/Playing/Stopped").single().positionTicks)
    }

    @Test
    fun endedIsPlayedAndStartsOverNextTime() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        r.end(10_000, 0, ended = true)
        r.flush()
        assertTrue(stored()!!.played)
        assertEquals(0, stored()!!.positionTicks)
    }

    @Test
    fun streamedItemsAreNotStoredLocally() = runTest {
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        r.end(30_000, 600_000, ended = true)
        r.flush()
        assertNull(stored())
    }

    @Test
    fun callsWithoutBeginAreIgnored() = runTest {
        val r = reporter()
        r.progress(10_000, 600_000, paused = false)
        r.end(30_000, 600_000, ended = false)
        r.flush()
        assertEquals(emptyList(), server.requests)
    }

    @Test
    fun reportsCarryTheTracksToldBeforeThem() = runTest {
        val r = reporter()
        r.tracks(audio = 1, subtitle = null)
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.tracks(audio = 2, subtitle = -1)
        r.progress(10_000, 600_000, paused = false)
        r.tracks(audio = 2, subtitle = 3)
        r.end(20_000, 600_000, ended = false)
        r.flush()
        assertEquals(1 to null, reports("/Sessions/Playing").single().let { it.audioStreamIndex to it.subtitleStreamIndex })
        // The first two waited in line: each still says what was so when it was made.
        assertEquals(2 to 3, reports("/Sessions/Playing/Stopped").single().let { it.audioStreamIndex to it.subtitleStreamIndex })
    }

    @Test
    fun aStartThatFailedIsSentAgainBeforeTheNextReport() = runTest {
        // Without it the server would take the reports for the playback before, which it may have asked to stop.
        var away = true
        server.on("/Sessions/Playing") { respond("", if (away) HttpStatusCode.ServiceUnavailable else HttpStatusCode.NoContent) }
        val r = reporter()
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 5_000)
        r.progress(10_000, 600_000, paused = false)
        r.flush()
        assertEquals(1, reports("/Sessions/Playing/Progress").size) // tried all the same
        assertFalse(r.awaitStart())

        away = false
        server.requests.clear()
        assertTrue(r.awaitStart())
        r.progress(20_000, 600_000, paused = false)
        r.end(30_000, 600_000, ended = false)
        r.flush()
        assertEquals("/Sessions/Playing", server.requests.first().url.encodedPath)
        assertEquals(50_000_000, reports("/Sessions/Playing").single().positionTicks)
        assertTrue(stored()!!.synced)
    }

    @Test
    fun aStartTheServerIsSlowToAnswerHoldsNothingUpAndIsNotRepeated() = runTest {
        var slow = true
        server.on("/Sessions/Playing") { if (slow) throw HttpRequestTimeoutException("http://h/Sessions/Playing", 3_000) else respond("", HttpStatusCode.NoContent) }
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        r.progress(10_000, 600_000, paused = false)
        r.progress(15_000, 600_000, paused = false)
        r.flush()
        assertEquals(1, reports("/Sessions/Playing").size)
        assertEquals(15_000L * 10_000, reports("/Sessions/Playing/Progress").last().positionTicks)

        // Whether the server has it must be known before it may send commands: it may never have been reached.
        assertFalse(r.awaitStart())
        slow = false
        assertTrue(r.awaitStart())
        assertEquals(3, reports("/Sessions/Playing").size)
        r.end(20_000, 600_000, ended = false)
        r.flush()
        assertEquals(200_000_000, reports("/Sessions/Playing/Stopped").single().positionTicks)
    }

    @Test
    fun aStartTheServerNeverAnswersInTimeIsNotSentForever() = runTest {
        server.on("/Sessions/Playing") { throw HttpRequestTimeoutException("http://h/Sessions/Playing", 3_000) }
        val r = reporter()
        r.begin(item, "ms1", storeLocally = false, startPositionMs = 0)
        val answers = List(4) { r.awaitStart() }
        assertEquals(listOf(false, false, true, true), answers)
        assertEquals(3, reports("/Sessions/Playing").size)
    }

    @Test
    fun aDownloadLeftPausedKeepsTheTimeItWasPausedAt() = runTest {
        // Else its old position would count as newer than where another device went on to meanwhile.
        val r = reporter()
        r.begin(item, "ms1", storeLocally = true, startPositionMs = 0)
        now = 5_000
        r.progress(10_000, 600_000, paused = true)
        now = 9_000
        r.progress(10_000, 600_000, paused = true) // another device asked where it is
        r.end(10_130, 600_000, ended = false) // mpv says the exact place a moment after the pause
        r.flush()
        assertEquals(5_000, stored()!!.updatedAt)

        r.begin(item, "ms1", storeLocally = true, startPositionMs = 10_000)
        r.progress(10_000, 600_000, paused = true)
        now = 12_000
        r.end(20_000, 600_000, ended = false) // it moved on
        r.flush()
        assertEquals(12_000, stored()!!.updatedAt)
    }
}

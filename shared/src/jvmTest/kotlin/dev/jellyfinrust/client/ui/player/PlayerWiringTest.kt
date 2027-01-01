package dev.jellyfinrust.client.ui.player

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.StandardTestDispatcher
import dev.jellyfinrust.client.ServerTimeouts
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.PlaybackReport
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.pendingWorkShutdownHook
import kotlinx.serialization.json.jsonObject
import dev.jellyfinrust.client.playback.ARTWORK_MAX_BYTES
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.SegmentAction
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.playback.StreamingBitrate
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.testing.FakeMediaControls
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.ui.navigation.Route
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerWiringTest {
    @Test
    fun quittingWhilePlayingWaitsForTheStopReport() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        val stopped = AtomicBoolean(false)
        server.on("/Sessions/Playing/Stopped") {
            delay(300)
            stopped.set(true)
            respond("", HttpStatusCode.NoContent)
        }
        val player = FakeVideoPlayer(releaseDelayMs = 600) // mpv shutting down takes a moment
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }

        val model = withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(2_000) { model.ui.first { it.title == "Test Movie" } }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 30_000, durationMs = 60_000)
        withTimeout(2_000) { model.ui.first { it.player.status == PlayerStatus.Playing } }

        withContext(Dispatchers.Main) { graph.navigator.disposeAll() } // what closing the window does
        pendingWorkShutdownHook(graph, timeoutMs = 2_000).run() // what the JVM runs on exit

        assertTrue(stopped.get(), "the stop report finished before exit")
        assertTrue(player.released, "the player was released before exit")
        val stop = server.requests.single { it.url.encodedPath == "/Sessions/Playing/Stopped" }
        assertEquals(300_000_000, ApiJson.decodeFromString(PlaybackReport.serializer(), (stop.body as TextContent).text).positionTicks)
        scope.cancel()
    }

    @Test
    fun thePlatformsMediaControlsShowTheItemWithItsPictureAndAStopFromThemLeavesThePlayer() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","ImageTags":{"Primary":"t1"},"MediaSources":[{"Id":"ms1"}]}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
        server.on("/Items/m1/Images/Primary") { respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK) }
        val player = FakeVideoPlayer()
        val controls = FakeMediaControls()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player, mediaControls = controls), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Movie("m1"))
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(5_000) { while (controls.shown.lastOrNull()?.artwork == null) delay(10) }
        assertEquals("Test Movie", controls.shown.last().title)
        assertEquals(listOf<Byte>(1, 2, 3), controls.shown.last().artwork!!.bytes.toList())
        val image = server.requests.single { it.url.encodedPath == "/Items/m1/Images/Primary" }
        assertEquals("t1", image.url.parameters["tag"])
        assertTrue(image.headers["Authorization"]!!.contains("tok"), "the picture is asked for as the signed-in user")
        assertTrue("ApiKey" !in image.url.toString() && "tok" !in image.url.toString(), "the token is in no URL")

        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 30_000, durationMs = 60_000)
        withTimeout(2_000) { while (controls.shown.last().status != NowPlayingStatus.Playing) delay(10) }
        withContext(Dispatchers.Main) { controls.send(RemoteCommand.Stop) } // the app was swiped from the recent apps
        assertEquals(Route.Movie("m1"), graph.navigator.current.route)
        // The controls keep the swiped-away app alive until the server has the stop report: they close after it, not before.
        withTimeout(5_000) { while (controls.closed == 0) delay(10) }
        assertEquals(1, server.requests.count { it.url.encodedPath == "/Sessions/Playing/Stopped" })
        assertEquals(1, controls.closed)
        withTimeout(5_000) { while (!player.released) delay(10) }
        val stop = server.requests.single { it.url.encodedPath == "/Sessions/Playing/Stopped" }
        assertEquals(300_000_000, ApiJson.decodeFromString(PlaybackReport.serializer(), (stop.body as TextContent).text).positionTicks)
        scope.cancel()
    }

    @Test
    fun theSegmentsOfThePlayingSourceComeFromTheServer() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}""")
        server.json("/MediaSegments/ms1", """{"Items":[{"Type":"Intro","StartTicks":100000000,"EndTicks":400000000}]}""")
        val player = FakeVideoPlayer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        val model = withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(5_000) { model.ui.first { it.title == "Test Movie" } }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 20_000, durationMs = 60_000)
        withTimeout(5_000) { model.ui.first { it.skip?.label == "Skip intro" } }
        graph.settings.segmentAction(SegmentKind.Intro).set(SegmentAction.Skip)
        player.state.value = player.state.value.copy(positionMs = 20_250)
        withTimeout(5_000) { model.ui.first { it.skip?.label == "Intro skipped" } }
        assertTrue("seekTo=40000" in player.calls)
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }

    @Test
    fun aPlatformWithoutMediaControlsAsksForNoPicture() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","ImageTags":{"Primary":"t1"},"MediaSources":[{"Id":"ms1"}]}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Items/m1/Images/Primary") { respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK) }
        val player = FakeVideoPlayer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine)) // as the desktop
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        val model = withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(5_000) { model.ui.first { it.title == "Test Movie" } }
        withTimeout(2_000) { while (server.requests.none { it.url.encodedPath == "/Sessions/Playing" }) delay(10) }
        delay(200)
        assertTrue(server.requests.none { it.url.encodedPath == "/Items/m1/Images/Primary" })
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }

    @Test
    fun aPictureIsTakenOnlyWhenItIsThereAndSmall() = runBlocking {
        val server = MockServer()
        server.on("/small") { respond(ByteArray(ARTWORK_MAX_BYTES), HttpStatusCode.OK) }
        server.on("/large") { respond(ByteArray(ARTWORK_MAX_BYTES + 1), HttpStatusCode.OK) }
        server.on("/denied") { respond("no", HttpStatusCode.Unauthorized) }
        server.on("/broken") { throw java.io.IOException("connection reset") }
        server.on("/slow") { awaitCancellation() }
        val http = createHttpClient(server.engine)
        assertEquals(ARTWORK_MAX_BYTES, loadArtwork(http, "http://h/small")?.bytes?.size)
        assertEquals(null, loadArtwork(http, "http://h/large"))
        assertEquals(null, loadArtwork(http, "http://h/denied"))
        assertEquals(null, loadArtwork(http, "http://h/missing"))
        assertEquals(null, loadArtwork(http, "http://h/broken"))
        assertEquals(null, loadArtwork(http, "http://h/slow", timeoutMs = 200))
        http.close()
    }

    /** A graph signed in to a server that offers only a transcode of `m1`, resumed at 5 minutes. */
    private suspend fun transcodingGraph(server: MockServer, player: FakeVideoPlayer, platform: FakePlatformServices = FakePlatformServices(player = player)): Pair<AppGraph, CoroutineScope> {
        server.json(
            "/Users/u1/Items/m1",
            """{"Id":"m1","Name":"Test Movie","Type":"Movie","RunTimeTicks":6000000000,"MediaSources":[{"Id":"ms1","MediaStreams":[{"Index":0,"Type":"Video","Codec":"hevc"}]}],"UserData":{"PlaybackPositionTicks":3000000000,"Played":false}}""",
        )
        server.on("/Playback/BitrateTest") { respond(ByteArray(1_000_000), HttpStatusCode.OK) }
        server.json(
            "/Items/m1/PlaybackInfo",
            """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,
               "TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps9&stream_token=t"}],"PlaySessionId":"ps9"}""",
        )
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(platform, scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        return graph to scope
    }

    private suspend fun open(graph: AppGraph, restart: Boolean = false, bitrateWaitMs: Long = 6_000L): PlayerModel = withContext(Dispatchers.Main) {
        graph.navigator.push(Route.Player("m1"))
        graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1", restart, bitrateWaitMs) }
    }

    @Test
    fun restartingAResumedTranscodeOpensAtZeroAndStillReportsTheResumePoint() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val player = FakeVideoPlayer()
        val (graph, scope) = transcodingGraph(server, player)
        open(graph, restart = true)
        withTimeout(5_000) { while (player.opened == null) delay(10) }
        val url = (player.opened!!.first as dev.jellyfinrust.client.playback.PlaybackSource.Remote).url
        assertTrue("StartTimeTicks" !in url, url) // the server starts it at 0
        assertEquals(0L, player.opened!!.third)
        withTimeout(2_000) { while (server.requests.none { it.url.encodedPath == "/Sessions/Playing" }) delay(10) }
        val start = ApiJson.decodeFromString(PlaybackReport.serializer(), (server.requests.first { it.url.encodedPath == "/Sessions/Playing" }.body as TextContent).text)
        assertEquals(3_000_000_000, start.positionTicks) // a restart that never plays must not move the resume point
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }

    @Test
    fun theAppRemembersWhichItemsFailedToDecodeAndAsksForATranscodeNextTime() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val player = FakeVideoPlayer()
        val (graph, scope) = transcodingGraph(server, player)
        // A server that offers direct play until it is asked not to.
        server.on("/Items/m1/PlaybackInfo") { request ->
            val body = (request.body as TextContent).text
            val transcode = "\"EnableDirectPlay\":false" in body
            respond(
                """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":${!transcode},"SupportsDirectStream":${!transcode},
                   "TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps9&stream_token=t"}],"PlaySessionId":"ps9"}""",
                HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"),
            )
        }
        open(graph)
        withTimeout(5_000) { while (player.opened == null) delay(10) }
        player.state.value = PlayerState(status = PlayerStatus.Error, error = "x", decodeFailure = true)
        withTimeout(5_000) { while (graph.decodeFailures.isEmpty()) delay(10) }
        assertEquals(setOf("m1"), graph.decodeFailures)
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        // The next play of the item asks for a transcode at once.
        player.opened = null
        player.state.value = PlayerState()
        open(graph)
        withTimeout(5_000) { while (player.opened == null) delay(10) }
        val asked = server.requests.filter { it.url.encodedPath == "/Items/m1/PlaybackInfo" }.map { ApiJson.parseToJsonElement((it.body as TextContent).text) as kotlinx.serialization.json.JsonObject }
        assertTrue(asked.first()["EnableDirectPlay"] == null)
        assertEquals(listOf("false", "false"), asked.drop(1).map { it["EnableDirectPlay"].toString() })
        assertTrue((player.opened!!.first as dev.jellyfinrust.client.playback.PlaybackSource.Remote).url.contains("master.m3u8"))
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }

    @Test
    fun theProfileSentIsTheOneOfTheDevicesCapabilities() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val player = FakeVideoPlayer()
        val caps = dev.jellyfinrust.client.playback.DeviceCapabilities(
            video = listOf(dev.jellyfinrust.client.playback.VideoCodecCapability("av1", setOf("main"), null, 3840, 2160)),
            audio = listOf(dev.jellyfinrust.client.playback.AudioCodecCapability("opus", 2)),
            containers = listOf("mkv"), subtitleFormats = listOf("srt"),
        )
        val (graph, scope) = transcodingGraph(server, player, FakePlatformServices(player = player, capabilities = caps))
        open(graph)
        withTimeout(5_000) { while (player.opened == null) delay(10) }
        val body = ApiJson.parseToJsonElement((server.requests.first { it.url.encodedPath == "/Items/m1/PlaybackInfo" }.body as TextContent).text) as kotlinx.serialization.json.JsonObject
        val profile = (body["DeviceProfile"] as kotlinx.serialization.json.JsonObject)
        assertEquals("\"Test\"", profile["Name"].toString()) // the platform's device name
        assertTrue("\"VideoCodec\":\"av1\"" in profile["DirectPlayProfiles"].toString(), profile.toString())
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }

    @Test
    fun theAppAsksTheServerWithItsProfileAndPlaysTheTranscodeItOffersReportingIt() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1","MediaStreams":[{"Index":0,"Type":"Video","Codec":"hevc","Width":3840,"Height":2160}]}]}""")
        server.on("/Playback/BitrateTest") { respond(ByteArray(1_000_000), HttpStatusCode.OK) }
        server.json(
            "/Items/m1/PlaybackInfo",
            """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,
               "TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps9&stream_token=t"}],"PlaySessionId":"ps9"}""",
        )
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }

        val model = withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(5_000) { model.ui.first { it.title == "Test Movie" } }
        withTimeout(2_000) { while (player.opened == null) delay(10) }
        assertEquals(
            dev.jellyfinrust.client.playback.PlaybackSource.Remote("http://h/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps9&stream_token=t&MaxWidth=1920&MaxHeight=1080"), // scaled to the device's H.264
            player.opened!!.first,
        )
        val asked = ApiJson.parseToJsonElement((server.requests.single { it.url.encodedPath == "/Items/m1/PlaybackInfo" }.body as TextContent).text)
            as kotlinx.serialization.json.JsonObject
        assertTrue(asked["DeviceProfile"] != null && asked["MaxStreamingBitrate"] != null)
        withTimeout(2_000) { while (server.requests.none { it.url.encodedPath == "/Sessions/Playing" }) delay(10) }
        val start = ApiJson.decodeFromString(PlaybackReport.serializer(), (server.requests.first { it.url.encodedPath == "/Sessions/Playing" }.body as TextContent).text)
        assertEquals("Transcode", start.playMethod)
        assertEquals(null, start.playSessionId) // naming it would stop the transcode: only the stop report does
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }

    @Test
    fun restartOpensAtZeroWhereAPlainPlayResumes() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json(
            "/Users/u1/Items/m1",
            """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}],"UserData":{"PlaybackPositionTicks":300000000,"Played":false}}""",
        )
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        suspend fun openedAt(restart: Boolean): Long? {
            val player = FakeVideoPlayer()
            val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine))
            graph.start()
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
            val model = withContext(Dispatchers.Main) {
                graph.navigator.push(Route.Player("m1", restart))
                graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1", restart) }
            }
            withTimeout(2_000) { model.ui.first { it.title == "Test Movie" } }
            withTimeout(2_000) { while (player.opened == null) delay(10) } // it is opened just after the title is shown
            return player.opened?.third
        }
        assertEquals(30_000L, openedAt(restart = false))
        assertEquals(0L, openedAt(restart = true))
        scope.cancel()
    }

    @Test
    fun comingBackWaitsOnlyForThePlaybackReports() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(MockServer().engine))
        graph.pendingScope.launch { awaitCancellation() } // a player release that takes long
        withTimeout(1_000) { graph.awaitPlaybackReports() }
        scope.cancel()
    }

    @Test
    fun comingBackWaitsForAStopReportBehindOneInFlight() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)) // the reports pass in virtual time
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(MockServer().engine))
        val stopSent = AtomicBoolean(false)
        // A progress report in flight, then the stop report, each close to a report's own timeout.
        graph.playbackReports.enqueue { delay(JellyfinApi.REPORT_TIMEOUT_MS - 200) }
        graph.playbackReports.enqueue { delay(JellyfinApi.REPORT_TIMEOUT_MS - 200); stopSent.set(true) }
        graph.awaitPlaybackReports() // as Play pressed right after closing does
        assertTrue(stopSent.get(), "the position is read only after the stop report")
        scope.cancel()
    }

    @Test
    fun signingOutRightAfterClosingStillSendsTheStopReport() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}""")
        val completed = mutableListOf<String>()
        fun done(what: String) = synchronized(completed) { completed += what }
        val progressMayFinish = CompletableDeferred<Unit>()
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Progress") {
            progressMayFinish.await() // a slow network
            done("progress")
            respond("", HttpStatusCode.NoContent)
        }
        server.on("/Sessions/Playing/Stopped") { done("stopped"); respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Logout") { done("logout"); respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        val model = withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(2_000) { model.ui.first { it.title == "Test Movie" } }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 20_000, durationMs = 60_000)
        withTimeout(2_000) { model.ui.first { it.player.status == PlayerStatus.Playing } }
        player.state.value = PlayerState(status = PlayerStatus.Paused, positionMs = 30_000, durationMs = 60_000) // reports progress
        withTimeout(2_000) { while (server.requests.none { it.url.encodedPath == "/Sessions/Playing/Progress" }) delay(10) }

        withContext(Dispatchers.Main) {
            model.close()
            graph.navigator.pop()
            graph.signOut()
        }
        withTimeout(2_000) { graph.sessionRepository.session.first { it == null } } // signed out at once
        progressMayFinish.complete(Unit)
        graph.finishPendingWork(timeoutMs = 3_000)

        assertEquals(listOf("progress", "stopped", "logout"), synchronized(completed) { completed.toList() })
        val stop = server.requests.single { it.url.encodedPath == "/Sessions/Playing/Stopped" }
        assertTrue("Token=\"tok\"" in stop.headers["Authorization"].orEmpty(), "sent with the session it was playing in")
        assertEquals(300_000_000, ApiJson.decodeFromString(PlaybackReport.serializer(), (stop.body as TextContent).text).positionTicks)
        scope.cancel()
    }

    @Test
    fun onASlowServerTheStopReportStillGoesOutBeforeTheLogout() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}""")
        val events = mutableListOf<String>()
        fun event(what: String) = synchronized(events) { events += what }
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        // Each report takes 1 s: under a report's own timeout of 1.5 s here, and the two together longer than a wait for one.
        val timeouts = ServerTimeouts(reportMs = 1_500, logoutMs = 2_000, marginMs = 100)
        val answerMs = 1_000L
        assertTrue(answerMs < timeouts.reportMs && 2 * answerMs > timeouts.reportMs + timeouts.marginMs)
        server.on("/Sessions/Playing/Progress") { delay(answerMs); event("progress answered"); respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { delay(answerMs); event("stopped answered"); respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Logout") { event("logout"); respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine), timeouts)
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        val model = withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(2_000) { model.ui.first { it.title == "Test Movie" } }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 20_000, durationMs = 60_000)
        withTimeout(2_000) { model.ui.first { it.player.status == PlayerStatus.Playing } }
        player.state.value = PlayerState(status = PlayerStatus.Paused, positionMs = 30_000, durationMs = 60_000) // reports progress
        withTimeout(2_000) { while (server.requests.none { it.url.encodedPath == "/Sessions/Playing/Progress" }) delay(10) }

        withContext(Dispatchers.Main) { // the stop report waits behind the progress report in flight
            model.close()
            graph.navigator.pop()
            graph.signOut()
        }
        pendingWorkShutdownHook(graph).run() // and the app quits at once, with the graph's exit budget

        assertEquals(listOf("progress answered", "stopped answered", "logout"), synchronized(events) { events.toList() })
        scope.cancel()
    }

    @Test
    fun theSleepTimerSendsTheStopReportBeforeExitingAndResetsTheBackStack() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        val stopped = AtomicBoolean(false)
        server.on("/Sessions/Playing/Stopped") {
            delay(200)
            stopped.set(true)
            respond("", HttpStatusCode.NoContent)
        }
        val stoppedAtExit = CompletableDeferred<Boolean>()
        val player = FakeVideoPlayer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val platform = FakePlatformServices(player = player, sleepMinuteMs = 1, onExit = { stoppedAtExit.complete(stopped.get()); true })
        val graph = AppGraph.create(platform, scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        graph.navigator.resetTo(Route.Home)
        val model = withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Movie("m1"))
            graph.navigator.push(Route.Player("m1"))
            graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
        }
        withTimeout(2_000) { model.ui.first { it.title == "Test Movie" } }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 30_000, durationMs = 60_000)
        withTimeout(2_000) { model.ui.first { it.player.status == PlayerStatus.Playing } }

        withContext(Dispatchers.Main) { model.setSleepTimer(30) } // 30 ms

        assertTrue(withTimeout(5_000) { stoppedAtExit.await() }, "the stop report reached the server before the app exited")
        // Wait for the final state, not an intermediate one: the stack is read from this thread.
        withTimeout(2_000) { while (graph.navigator.entries.singleOrNull()?.route != Route.Home) delay(10) }
        assertTrue("stop" in player.calls)
        scope.cancel()
    }

    @Test
    fun aLateSleepTimerExitsTheAppWhenThePlatformSaysItIsNotOnScreen() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}""")
        val exited = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val platform = FakePlatformServices(player = FakeVideoPlayer(), sleepMinuteMs = 1, onExit = { exited.complete(Unit) }, onScreen = false)
        val graph = AppGraph.create(platform, scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        graph.navigator.resetTo(Route.Home)
        val start = System.currentTimeMillis()
        val sleptMs = AtomicLong(0)
        withContext(Dispatchers.Main) {
            graph.navigator.push(Route.Player("m1"))
            val model = graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1", sleepClock = { start + sleptMs.get() }, openingMs = 200) }
            model.setSleepTimer(30) // 30 ms, which pass while the device sleeps
            sleptMs.set(3_600_000)
        }
        withTimeout(10_000) { exited.await() }
        scope.cancel()
    }

    @Test
    fun theStoredSubtitlePreferencesDecideWhatPlaybackStartsOnAndAreRefreshedWhenAnItemOpens() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.json(
            "/Users/u1/Items/m1",
            """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1","MediaStreams":[
                {"Index":0,"Type":"Video","Codec":"h264"},
                {"Index":1,"Type":"Audio","Codec":"aac","Language":"eng"},
                {"Index":2,"Type":"Subtitle","Codec":"subrip","Language":"hun"},
                {"Index":3,"Type":"Subtitle","Codec":"subrip","Language":"eng"}]}]}""",
        )
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Progress") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
        val language = java.util.concurrent.atomic.AtomicReference("hun")
        server.on("/DisplayPreferences/usersettings") {
            respond(
                """{"CustomPrefs":{"subtitleLanguagePreference":"${language.get()}","subtitleMode":"Default"}}""",
                HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"),
            )
        }
        fun prefsRequests() = server.requests.count { it.url.encodedPath == "/DisplayPreferences/usersettings" }
        suspend fun until(what: String, condition: suspend () -> Boolean) {
            try {
                withTimeout(3_000) { while (!condition()) delay(10) }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError("timed out waiting for $what")
            }
        }
        val player = FakeVideoPlayer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(player = player), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        val owner = "srv1" to "u1"
        until("the preferences stored in the background") { graph.subtitlePrefs.stored(owner).language == "hun" }

        // The tracks as the player lists them: Hungarian is track 1, English track 2.
        suspend fun openAndSubtitleChosen(): List<String> {
            player.calls.clear()
            player.state.value = PlayerState()
            val model = withContext(Dispatchers.Main) {
                graph.navigator.push(Route.Player("m1"))
                graph.navigator.model(graph.navigator.current) { playerModel(graph, "m1") }
            }
            withTimeout(2_000) { model.ui.first { it.title == "Test Movie" } }
            player.state.value = PlayerState(
                status = PlayerStatus.Playing, durationMs = 60_000,
                audioTracks = listOf(dev.jellyfinrust.client.playback.Track(1, null, "eng", "aac", true, external = false)),
                subtitleTracks = listOf(
                    dev.jellyfinrust.client.playback.Track(1, null, "hun", "subrip", false, external = false),
                    dev.jellyfinrust.client.playback.Track(2, null, "eng", "subrip", false, external = false),
                ),
            )
            // The model looks through the tracks on its own thread: wait for its choice.
            until("the subtitle choice") { synchronized(player.calls) { player.calls.any { it.startsWith("subtitle=") } } }
            val chosen = synchronized(player.calls) { player.calls.filter { it.startsWith("subtitle=") } }
            withContext(Dispatchers.Main) { graph.navigator.pop() }
            return chosen
        }

        val before = prefsRequests()
        assertEquals(listOf("subtitle=1"), openAndSubtitleChosen(), "the stored Hungarian preference")
        until("a request for fresh preferences when the item opened") { prefsRequests() > before }

        language.set("eng") // changed in the web while the app stayed open
        val beforeSecond = prefsRequests()
        openAndSubtitleChosen() // reads the copy it has, and asks for a fresh one
        until("another request when the item opened again") { prefsRequests() > beforeSecond }
        until("the new preference stored") { graph.subtitlePrefs.stored(owner).language == "eng" }
        assertEquals(listOf("subtitle=2"), openAndSubtitleChosen(), "the refreshed English preference")
        scope.cancel()
    }

    @Test
    fun aBandwidthTestTooSlowToWaitForStillFinishesAndIsUsedByTheNextPlay() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val player = FakeVideoPlayer()
        val (graph, scope) = transcodingGraph(server, player)
        // Slower than a play waits (0.1 s in this test), but it does arrive: the server holds it back until the play has opened.
        val mayArrive = CompletableDeferred<Unit>()
        server.on("/Playback/BitrateTest") {
            mayArrive.await()
            delay(350) // the download then takes over 0.3 s: long enough to be trusted, so that no larger one follows
            respond(ByteArray(500_000), HttpStatusCode.OK)
        }
        open(graph, bitrateWaitMs = 100)
        // The play opens while the test is still running: its request carries the default.
        withTimeout(5_000) { while (player.opened == null) delay(10) }
        val first = server.requests.first { it.url.encodedPath == "/Items/m1/PlaybackInfo" }
        assertEquals(StreamingBitrate.DEFAULT_BITRATE.toString(), ApiJson.parseToJsonElement((first.body as TextContent).text).jsonObject["MaxStreamingBitrate"].toString())
        mayArrive.complete(Unit)
        // The measurement went on in the app, and its result is kept: the next play asks with it, without testing again.
        withTimeout(5_000) { while (server.requests.count { it.url.encodedPath == "/Items/m1/PlaybackInfo" } < 1 || graph.streamingBitrate.cachedFor(graph.sessionRepository.session.value!!.serverId + graph.sessionRepository.session.value!!.userId) == null) delay(20) }
        val tests = server.requests.count { it.url.encodedPath == "/Playback/BitrateTest" }
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        player.opened = null
        open(graph, bitrateWaitMs = 100)
        withTimeout(5_000) { while (player.opened == null) delay(10) }
        val second = server.requests.last { it.url.encodedPath == "/Items/m1/PlaybackInfo" }
        val limit = ApiJson.parseToJsonElement((second.body as TextContent).text).jsonObject["MaxStreamingBitrate"]!!.toString().toLong()
        assertTrue(limit < StreamingBitrate.DEFAULT_BITRATE, "limit $limit")
        assertEquals(tests, server.requests.count { it.url.encodedPath == "/Playback/BitrateTest" })
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }

    @Test
    fun aTranscodeIsScaledToTheLandscapeBoundNotTheOrientationFreeOne() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val player = FakeVideoPlayer()
        // A decoder that says 1920 x 1920 (what a direct play is held to) and 1920 x 1088 when turned landscape (what a transcode is scaled to).
        val caps = dev.jellyfinrust.client.playback.DeviceCapabilities(
            video = listOf(dev.jellyfinrust.client.playback.VideoCodecCapability("h264", setOf("high"), 41, 1920, 1920, transcodeWidth = 1920, transcodeHeight = 1088)),
            audio = listOf(dev.jellyfinrust.client.playback.AudioCodecCapability("aac", 2)), containers = listOf("mkv"), subtitleFormats = emptyList(),
        )
        val (graph, scope) = transcodingGraph(server, player, FakePlatformServices(player = player, capabilities = caps))
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1","MediaStreams":[{"Index":0,"Type":"Video","Codec":"hevc","Width":3840,"Height":2160}]}]}""")
        open(graph)
        withTimeout(5_000) { while (player.opened == null) delay(10) }
        val url = (player.opened!!.first as dev.jellyfinrust.client.playback.PlaybackSource.Remote).url
        assertTrue("MaxWidth=1920&MaxHeight=1080" in url, url) // 16:9 fitted into the 1920 x 1088 landscape bound (not the 1920 x 1920 one)
        withContext(Dispatchers.Main) { graph.navigator.disposeAll() }
        scope.cancel()
    }
}

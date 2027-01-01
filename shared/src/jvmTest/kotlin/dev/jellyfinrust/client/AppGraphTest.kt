package dev.jellyfinrust.client

import io.ktor.client.plugins.HttpTimeoutCapability
import dev.jellyfinrust.client.api.PlaybackReport
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.download.BackgroundQueue
import dev.jellyfinrust.client.download.DownloadBackground
import dev.jellyfinrust.client.download.DownloadEnded
import dev.jellyfinrust.client.download.DownloadStatus
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.BatterySaverMode
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.downloadRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import androidx.room.Room
import dev.jellyfinrust.client.data.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertFails
import kotlinx.coroutines.Job

class AppGraphTest {
    @Test
    fun signingInProbesTheServerAtOnce() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(server.engine))
        graph.start()
        delay(200)
        assertEquals(ConnectionState.Unknown, graph.connectivity.state.value) // no session: nothing to check yet

        graph.sessionRepository.signIn("http://h", "admin", "admin")

        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
        scope.cancel()
    }

    @Test
    fun startRecoversDownloadsAQuitCutOff() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(MockServer().engine))
        val dao = graph.database.downloadDao()
        dao.upsert(
            DownloadEntity(
                itemId = "m1", serverId = "srv1", userId = "u1", kind = "Movie", seriesId = null, seasonId = null,
                title = "Test Movie", sortKey = 0, metadataJson = "{}", mediaSourceId = "m1", container = "mkv",
                expectedBytes = 10, downloadedBytes = 5, state = DownloadState.Downloading, error = null, createdAt = 1,
            ),
        )

        graph.start()

        withTimeout(2_000) { dao.observe("srv1", "u1", "m1").first { it?.state == DownloadState.Queued } }
        scope.cancel()
    }

    @Test
    fun aSettingChangedRightBeforeQuittingIsThereAtTheNextStart() = runBlocking {
        val file = java.io.File.createTempFile("jfr-settings", ".db").apply { delete(); deleteOnExit() }
        val services = { FakePlatformServices(database = { Room.databaseBuilder<AppDatabase>(file.path) }) }
        val first = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(services(), first, createHttpClient(MockServer().engine))
        graph.start()
        graph.settings.afterEpisode.set(AfterEpisode.Ask)
        graph.finishPendingWork(2_000)
        graph.close()
        first.cancel()

        val second = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val restarted = AppGraph.create(services(), second, createHttpClient(MockServer().engine))
        restarted.start()
        assertEquals(AfterEpisode.Ask, restarted.settings.afterEpisode.value.value)
        restarted.close()
        second.cancel()
    }

    @Test
    fun thePlatformIsToldOfTheDownloadsAndCanHoldAndCancelThem() = runBlocking {
        class Background : DownloadBackground {
            val statuses = MutableStateFlow<List<DownloadStatus?>>(emptyList())
            lateinit var queue: BackgroundQueue
            override fun attach(queue: BackgroundQueue) { this.queue = queue }
            override fun show(status: DownloadStatus?) = statuses.update { it + status }
            override fun ended(download: DownloadEnded) = Unit
            override fun askToNotify() = Unit
        }
        val background = Background()
        val server = MockServer().apply { publicInfo(); auth() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(downloadBackground = background), scope, createHttpClient(server.engine))
        graph.start()
        withTimeout(5_000) { background.statuses.first { it == listOf(null) } } // an app started for its downloads learns that there are none
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        val session = graph.sessionRepository.session.value!!
        background.queue.hold(true)
        val dao = graph.database.downloadDao()
        for (id in listOf("m1", "m2", "m3")) dao.upsert(downloadRow(id, DownloadState.Queued).copy(serverId = session.serverId, userId = session.userId))
        withTimeout(5_000) { background.statuses.first { it.last()?.waiting == 2 } }

        background.queue.cancel("m1")
        withTimeout(5_000) { background.statuses.first { it.last()?.itemId == "m2" } }
        background.queue.cancel(null)
        withTimeout(5_000) { background.statuses.first { it.last() == null } }
        scope.cancel()
    }

    @Test
    fun startupErrorIsReportedNotThrown() = runBlocking {
        val platform = FakePlatformServices(database = { throw UnsatisfiedLinkError("no sqlite for this CPU") })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val result = AppGraph.startOrFail({ platform }, scope)
        val failed = assertIs<Startup.Failed>(result)
        assertEquals("no sqlite for this CPU", failed.reason)
        assertEquals(platform.dirs.root.toString(), failed.dataFolder)
        scope.cancel()
    }

    @Test
    fun platformThatFailsToBuildIsReported() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val failed = assertIs<Startup.Failed>(AppGraph.startOrFail({ throw IllegalStateException("no Application Support folder") }, scope))
        assertEquals(null, failed.dataFolder)
        assertEquals("no Application Support folder", failed.reason)
        scope.cancel()
    }

    @Test
    fun failedStartClosesWhatItOpened() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var opened: AppGraph? = null
        val result = AppGraph.startOrFail({ FakePlatformServices() }, scope) { graph ->
            opened = graph
            error("bad schema")
        }
        assertIs<Startup.Failed>(result)
        assertFalse(opened!!.http.coroutineContext[Job]!!.isActive)
        assertFails { opened.database.keyValueDao().get("device_id") }
        scope.cancel()
    }

    @Test
    fun corruptDatabaseClosesWhatCreateOpened(): Unit = runBlocking {
        val file = java.io.File.createTempFile("jfr-corrupt", ".db").apply { writeText("this is not a database, just text that fills the header") }
        val platform = FakePlatformServices(database = { Room.databaseBuilder<AppDatabase>(name = file.absolutePath) })
        val http = createHttpClient(MockServer().engine)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        assertFails { AppGraph.create(platform, scope, http) }
        assertFalse(http.coroutineContext[Job]!!.isActive)
        scope.cancel()
        file.delete()
    }

    @Test
    fun startupReturnsAStartedGraph() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        assertIs<Startup.Ready>(AppGraph.startOrFail({ FakePlatformServices() }, scope))
        scope.cancel()
    }

    @Test
    fun shutdownHookWaitsForPendingSignOut() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val logoutStarted = CompletableDeferred<Unit>()
        var logoutDone = false
        server.on("/Sessions/Logout") { logoutStarted.complete(Unit); delay(300); logoutDone = true; respond("", HttpStatusCode.NoContent) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")

        graph.signOut()
        logoutStarted.await()
        pendingWorkShutdownHook(graph, timeoutMs = 2_000).run() // what the JVM runs on Cmd+Q or System.exit

        assertTrue(logoutDone)
        // Closed once the work is done. The job ends a moment later, with the timeout timer of the last request.
        withTimeout(5_000) { graph.http.coroutineContext[Job]!!.join() }
        scope.cancel()
    }

    @Test
    fun pendingSignOutFinishesBeforeShutdown() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val logoutStarted = CompletableDeferred<Unit>()
        server.on("/Sessions/Logout") { logoutStarted.complete(Unit); delay(300); respond("", HttpStatusCode.NoContent) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(server.engine))
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")

        graph.signOut()
        logoutStarted.await()
        graph.finishPendingWork(timeoutMs = 2_000)

        assertTrue(server.requests.any { it.url.encodedPath == "/Sessions/Logout" })
        assertTrue(graph.pendingWorkDone())
        scope.cancel()
    }

    @Test
    fun signOutThenQuitRevokesTheTokenWithinTheExitBudget() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val logoutStarted = CompletableDeferred<Unit>()
        val logoutDone = java.util.concurrent.atomic.AtomicBoolean(false)
        server.on("/Sessions/Logout") {
            logoutStarted.complete(Unit)
            delay(300)
            logoutDone.set(true)
            respond("", HttpStatusCode.NoContent)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // Shorter than the app's, so that the wait below is short; the app's own are checked in the next test.
        val timeouts = ServerTimeouts(reportMs = 100, logoutMs = 5_000, marginMs = 100)
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(server.engine), timeouts)
        graph.start()
        graph.sessionRepository.signIn("http://h", "admin", "admin")
        // A playback report stuck on a slow network: sign-out waits for it only so long.
        graph.playbackReports.enqueue { logoutStarted.await() }

        graph.signOut()
        pendingWorkShutdownHook(graph).run() // the graph's exit budget, as on Cmd+Q right after signing out

        assertTrue(logoutDone.get(), "the server was told before the app closed its connections")
        scope.cancel()
    }

    @Test
    fun theAppsWaitsCoverTheServerCallsTheyWaitFor() {
        assertEquals(3_000, JellyfinApi.REPORT_TIMEOUT_MS)
        assertEquals(5_000, JellyfinApi.LOGOUT_TIMEOUT_MS)
        assertEquals(7_000, AppGraph.REPORTS_WAIT_MS) // a stop report behind one in flight
        assertEquals(13_000, AppGraph.EXIT_WAIT_MS) // that wait, then the logout
        assertTrue(AppGraph.REPORTS_WAIT_MS > 2 * JellyfinApi.REPORT_TIMEOUT_MS)
        assertTrue(AppGraph.EXIT_WAIT_MS > AppGraph.REPORTS_WAIT_MS + JellyfinApi.LOGOUT_TIMEOUT_MS)
    }

    @Test
    fun theGraphsTimeoutsAreTheAppsAndReachItsServerCalls() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/s1/Playing/Stop") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Logout") { respond("", HttpStatusCode.NoContent) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        suspend fun limits(timeouts: ServerTimeouts?): List<Long?> {
            val http = createHttpClient(server.engine)
            val graph = if (timeouts == null) AppGraph.create(FakePlatformServices(), scope, http)
            else AppGraph.create(FakePlatformServices(), scope, http, timeouts)
            assertEquals(timeouts ?: ServerTimeouts(), graph.timeouts)
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            server.requests.clear()
            graph.api.reportStopped(PlaybackReport("m1"))
            graph.api.sendPlaystateCommand("s1", "Stop")
            graph.api.logout()
            return server.requests.map { it.getCapabilityOrNull(HttpTimeoutCapability)?.requestTimeoutMillis }
        }

        assertEquals(listOf<Long?>(3_000, 3_000, 5_000), limits(null))
        assertEquals(listOf<Long?>(100, 100, 200), limits(ServerTimeouts(reportMs = 100, logoutMs = 200)))
        scope.cancel()
    }

    @Test
    fun startingListsTheDevicesCodecsOffTheCallersThread() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val platform = FakePlatformServices()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(platform, scope, createHttpClient(server.engine))
        val caller = Thread.currentThread().name
        graph.start()
        withTimeout(5_000) { while (platform.capabilityThreads.isEmpty()) delay(10) }
        // Warmed before the first play asks for them, so playing never waits for the list.
        assertTrue(platform.capabilityThreads.none { it == caller }, platform.capabilityThreads.toString())
        scope.cancel()
    }

    @Test
    fun batterySaverActiveReactsLiveToSystemAndSettingChanges() = runBlocking {
        val systemBatterySaver = MutableStateFlow(false)
        val platform = FakePlatformServices(systemBatterySaver = systemBatterySaver)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(platform, scope, createHttpClient(MockServer().engine))
        assertFalse(graph.batterySaverActive.value)

        systemBatterySaver.value = true
        withTimeout(2_000) { while (!graph.batterySaverActive.value) delay(10) }
        assertTrue(graph.batterySaverActive.value)

        graph.settings.batterySaverMode.set(BatterySaverMode.Off)
        withTimeout(2_000) { while (graph.batterySaverActive.value) delay(10) }
        assertFalse(graph.batterySaverActive.value)

        graph.settings.batterySaverMode.set(BatterySaverMode.On)
        systemBatterySaver.value = false
        withTimeout(2_000) { while (!graph.batterySaverActive.value) delay(10) }
        assertTrue(graph.batterySaverActive.value)

        scope.cancel()
    }
}

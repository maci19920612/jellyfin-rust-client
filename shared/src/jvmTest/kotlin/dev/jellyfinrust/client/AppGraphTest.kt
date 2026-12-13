package dev.jellyfinrust.client

import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.MockServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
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
}

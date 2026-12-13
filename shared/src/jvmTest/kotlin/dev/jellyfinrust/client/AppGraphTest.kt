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
import kotlin.test.assertTrue

class AppGraphTest {
    @Test
    fun signingInProbesTheServerAtOnce() = runBlocking {
        val server = MockServer().apply { publicInfo(); auth() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val graph = AppGraph.create(FakePlatformServices(), scope, createHttpClient(server.engine))
        graph.start()
        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Offline } } // no session yet

        graph.sessionRepository.signIn("http://h", "admin", "admin")

        withTimeout(2_000) { graph.connectivity.state.first { it == ConnectionState.Online } }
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

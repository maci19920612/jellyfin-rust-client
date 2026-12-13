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
import kotlin.test.Test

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
}

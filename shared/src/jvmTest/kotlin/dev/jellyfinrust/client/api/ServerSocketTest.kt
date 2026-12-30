package dev.jellyfinrust.client.api

import dev.jellyfinrust.client.testing.SocketServer
import dev.jellyfinrust.client.playback.SESSIONS_START
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/** [JellyfinApi.listen] over a real connection. */
class ServerSocketTest {
    private val server = SocketServer()
    private val http = createHttpClient(platformEngine)
    private val api = JellyfinApi(http, ClientInfo("Test", "dev-1")) { Credentials(server.url, "u1", "tok") }

    @AfterTest
    fun close() {
        http.close()
        server.close()
    }

    @Test
    fun givesTheServersMessagesAndSignsInWithTheHeader() = runBlocking {
        val open = CompletableDeferred<Unit>()
        val messages = Channel<String>(Channel.UNLIMITED)
        val listening = async { runCatching { api.listen({ open.complete(Unit) }) { messages.send(it) } } }
        withTimeout(5_000) { open.await() }
        server.send("""{"MessageType":"Playstate"}""")
        assertEquals("""{"MessageType":"Playstate"}""", withTimeout(5_000) { messages.receive() })
        val request = server.requests.single()
        assertEquals("GET /socket?deviceId=dev-1 HTTP/1.1", request.first())
        assertTrue(request.any { it.startsWith("Authorization:") && "Token=\"tok\"" in it }, "the token is not in the address")
        server.drop()
        withTimeout(5_000) { listening.await() } // it ends with the connection
        Unit
    }

    @Test
    fun sendsKeepAlives() = runBlocking {
        val listening = async { api.listen(keepAliveMs = 50, silenceMs = 5_000) {} }
        repeat(2) { assertEquals("""{"MessageType":"KeepAlive"}""", withContext(Dispatchers.IO) { server.received.poll(5, TimeUnit.SECONDS) }) }
        listening.cancel()
    }

    @Test
    fun theFirstMessageGoesBeforeEverythingElse() = runBlocking {
        val listening = async { api.listen(keepAliveMs = 50, silenceMs = 5_000, first = SESSIONS_START) {} }
        val received = withContext(Dispatchers.IO) { List(2) { server.received.poll(5, TimeUnit.SECONDS) } }
        assertEquals(listOf("""{"MessageType":"SessionsStart","Data":"0,1000"}""", """{"MessageType":"KeepAlive"}"""), received)
        listening.cancel()
    }

    @Test
    fun aListenerThatIsCancelledClosesTheConnection() = runBlocking {
        repeat(2) { n -> // the server takes the second only when the first is closed
            val open = CompletableDeferred<Unit>()
            val listening = async { api.listen({ open.complete(Unit) }) {} }
            withTimeout(5_000) { open.await() }
            assertEquals(n + 1, server.requests.size)
            listening.cancel()
        }
    }

    @Test
    fun aConnectionThatWentSilentEnds() = runBlocking {
        withTimeout(5_000) { api.listen(keepAliveMs = 50, silenceMs = 200) {} } // the test's server answers no keep-alive
    }

    @Test
    fun aServerWithoutASocketIsAFailure() = runBlocking {
        SocketServer(refuse = true).use { none ->
            val api = JellyfinApi(http, ClientInfo("Test", "dev-1")) { Credentials(none.url, "u1", "tok") }
            var opened = false
            assertFails { withTimeout(5_000) { api.listen({ opened = true }) {} } }
            assertEquals(1, none.requests.size)
            assertEquals(false, opened)
        }
    }
}

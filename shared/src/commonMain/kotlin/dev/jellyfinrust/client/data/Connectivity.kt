package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionState { Unknown, Online, Offline }

/**
 * Whether the server can be reached. Probes at start, after any failed request, and every
 * [retryIntervalMs] while offline. Nothing polls while online.
 */
class Connectivity(
    private val scope: CoroutineScope,
    private val probe: suspend () -> Boolean,
    private val retryIntervalMs: Long = 30_000,
) {
    private val current = MutableStateFlow(ConnectionState.Unknown)
    val state: StateFlow<ConnectionState> = current.asStateFlow()
    private val probeRequests = Channel<Unit>(Channel.CONFLATED)

    fun start() {
        scope.launch {
            while (isActive) {
                val reachable = try {
                    probe()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                current.value = if (reachable) ConnectionState.Online else ConnectionState.Offline
                if (reachable) {
                    probeRequests.receive()
                } else {
                    withTimeoutOrNull(retryIntervalMs) { probeRequests.receive() }
                }
            }
        }
    }

    fun reportFailure() {
        probeRequests.trySend(Unit)
    }

    fun reportSuccess() {
        current.value = ConnectionState.Online
    }

    /** Runs a server call, and re-probes when it fails because the server can't be reached. */
    suspend fun <T> guard(block: suspend () -> T): T = try {
        block().also { reportSuccess() }
    } catch (e: ApiException.Network) {
        reportFailure()
        throw e
    }
}

package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionState { Unknown, Online, Offline }

/**
 * Whether the server can be reached. Probes at start, after any failed request, and while offline
 * every [retryIntervalMs], or only every [backgroundRetryIntervalMs] while the app can't be seen
 * (to save power; it probes at once when it is seen again, and failed requests don't bring that probe forward). Nothing polls while online, or while
 * [probe] returns null (nothing to check, such as no session): the state is then Unknown.
 */
class Connectivity(
    private val scope: CoroutineScope,
    private val probe: suspend () -> Boolean?,
    private val retryIntervalMs: Long = 30_000,
    private val checkTimeoutMs: Long = 10_000,
    private val appVisible: StateFlow<Boolean> = MutableStateFlow(true),
    private val backgroundRetryIntervalMs: Long = BACKGROUND_RETRY_INTERVAL_MS,
) {
    private val current = MutableStateFlow(ConnectionState.Unknown)
    val state: StateFlow<ConnectionState> = current.asStateFlow()

    /** The server is known to be away and nobody looks: a request that can wait would only use power. */
    val sparing: Boolean get() = current.value == ConnectionState.Offline && !appVisible.value
    private val probeRequests = Channel<Unit>(Channel.CONFLATED)
    /** The app came on screen (true) or left it while offline. */
    private val visibilityChanges = Channel<Boolean>(Channel.CONFLATED)
    /** How many calls and probes the server has answered with success. */
    private val answers = MutableStateFlow(0)

    fun start() {
        scope.launch {
            appVisible.drop(1).collect { visible ->
                if (current.value == ConnectionState.Offline) visibilityChanges.trySend(visible)
            }
        }
        scope.launch {
            while (isActive) {
                val seen = appVisible.value
                val reachable = ask { probe() }
                if (reachable == false) {
                    if (!seen && appVisible.value) continue // the app came on screen meanwhile: look at once
                    waitWhileOffline()
                } else {
                    probeRequests.receive()
                }
            }
        }
    }

    /**
     * Waits until it is time to probe again while offline. Leaving the screen starts the longer wait;
     * coming back to it ends the wait. So does a [reportFailure] on screen; in the background something that plays
     * may fail every few seconds, which says nothing new.
     */
    private suspend fun waitWhileOffline() {
        visibilityChanges.tryReceive() // one from during the probe: what is true now is read below
        while (true) {
            val probeNow = withTimeoutOrNull(if (appVisible.value) retryIntervalMs else backgroundRetryIntervalMs) {
                var now: Boolean? = null
                while (now == null) {
                    now = select {
                        probeRequests.onReceive { if (sparing) null else true }
                        visibilityChanges.onReceive { visible -> visible }
                    }
                }
                now
            }
            if (probeNow != false) return
        }
    }

    /**
     * Runs a probe and shows what it says. It can hang on a dead connection long after the server is
     * back, so when another request was answered meanwhile its failure decides nothing: that answer
     * stands, and the server is probed again (it may also have gone away just after answering).
     */
    private suspend fun ask(probe: suspend () -> Boolean?): Boolean? {
        val before = answers.value
        val answer = try {
            probe()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (answer == false && answers.value != before) {
            reportFailure()
            return true
        }
        if (answer == true) answers.update { it + 1 }
        current.value = when (answer) {
            null -> ConnectionState.Unknown
            true -> ConnectionState.Online
            false -> ConnectionState.Offline
        }
        return answer
    }

    /**
     * Asks the server now, whatever is known about it, and tells whether it answered; a server that
     * hasn't after [checkTimeoutMs] counts as gone. For a refresh the user asks for, which must
     * neither wait for the next retry nor hang.
     */
    suspend fun check(): Boolean {
        val reachable = ask {
            var answer: Boolean? = false
            withTimeoutOrNull(checkTimeoutMs) { answer = probe() }
            answer
        }
        if (reachable == false) reportFailure() // so the retries go on from here
        return reachable != false
    }

    fun reportFailure() {
        probeRequests.trySend(Unit)
    }

    fun reportSuccess() {
        answers.update { it + 1 }
        current.value = ConnectionState.Online
    }

    /**
     * Runs a server call, and re-probes when it fails because the server may be down: a network
     * error, or any 5xx (a proxy such as nginx or Cloudflare answers 502-504, 520-524 or 530 for
     * an origin that is down). The probe decides: a healthy server answering 500 stays Online.
     */
    suspend fun <T> guard(block: suspend () -> T): T = try {
        block().also { reportSuccess() }
    } catch (e: ApiException.Network) {
        reportFailure()
        throw e
    } catch (e: ApiException.Http) {
        if (e.status >= 500) reportFailure()
        throw e
    }

    companion object {
        /** Nobody looks, and whatever the app does need from the server meanwhile tells by itself whether it is back. */
        const val BACKGROUND_RETRY_INTERVAL_MS = 5 * 60_000L
    }
}

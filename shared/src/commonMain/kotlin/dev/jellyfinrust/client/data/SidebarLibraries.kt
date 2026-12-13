package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * The libraries listed in the sidebar. Loaded on sign-in, and loaded again when the server comes
 * back online and when [retry] is called (the Home screen's reload), so added or removed libraries
 * show up. Until a first load works it is also tried on its own after a growing wait (5 s, doubling
 * up to 5 min); a failed refresh keeps the list already shown.
 */
class SidebarLibraries(
    private val source: suspend () -> List<BaseItemDto>,
    private val token: Flow<String?>,
    private val connection: Flow<ConnectionState>,
) {
    private val current = MutableStateFlow(emptyList<BaseItemDto>())
    val libraries: StateFlow<List<BaseItemDto>> = current.asStateFlow()
    /** Conflated, so a retry asked for while no session is being watched is kept, not dropped. */
    private val retries = Channel<Unit>(Channel.CONFLATED)

    fun start(scope: CoroutineScope) {
        scope.launch {
            token.distinctUntilChanged().collectLatest { token ->
                current.value = emptyList()
                if (token == null) return@collectLatest
                coroutineScope {
                    var loaded = false
                    var wait = FIRST_RETRY_MS
                    var scheduled: Job? = null
                    // Only a real return from Offline: Unknown -> Online is the first load succeeding.
                    val comeBack = flow {
                        var last: ConnectionState? = null
                        connection.collect { state ->
                            if (last == ConnectionState.Offline && state == ConnectionState.Online) emit(Unit)
                            last = state
                        }
                    }
                    merge(flowOf(Unit), comeBack, retries.receiveAsFlow()).collect {
                        scheduled?.cancel()
                        try {
                            current.value = source()
                            loaded = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (loaded) return@collect // keep the list shown; the next trigger refreshes it
                            val delayMs = wait
                            wait = (wait * 2).coerceAtMost(MAX_RETRY_MS)
                            scheduled = launch {
                                delay(delayMs)
                                retries.trySend(Unit)
                            }
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val FIRST_RETRY_MS = 5_000L
        const val MAX_RETRY_MS = 300_000L
    }

    /** Loads the list again if the last attempt failed. */
    fun retry() {
        retries.trySend(Unit)
    }
}

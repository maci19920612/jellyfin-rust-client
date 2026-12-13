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
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * The libraries listed in the sidebar. Loaded on sign-in; a failed load is tried again when the
 * server comes back online, when [retry] is called, and on its own after a growing wait
 * (5 s, doubling up to 5 min), so the list never stays empty for the session.
 */
class SidebarLibraries(
    private val source: suspend () -> List<BaseItemDto>,
    private val token: Flow<String?>,
    private val online: Flow<Boolean>,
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
                    val comeBack = online.distinctUntilChanged().filter { it }.map { }
                    merge(flowOf(Unit), comeBack, retries.receiveAsFlow()).collect {
                        if (loaded) return@collect
                        scheduled?.cancel()
                        try {
                            current.value = source()
                            loaded = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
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

package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.BaseItemDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * The libraries listed in the sidebar. Loaded on sign-in; a failed load is tried again when the
 * server comes back online and when [retry] is called, so the list never stays empty for the session.
 */
class SidebarLibraries(
    private val source: suspend () -> List<BaseItemDto>,
    private val token: Flow<String?>,
    private val online: Flow<Boolean>,
) {
    private val current = MutableStateFlow(emptyList<BaseItemDto>())
    val libraries: StateFlow<List<BaseItemDto>> = current.asStateFlow()
    private val retries = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun start(scope: CoroutineScope) {
        scope.launch {
            token.distinctUntilChanged().collectLatest { token ->
                current.value = emptyList()
                if (token == null) return@collectLatest
                var loaded = false
                val comeBack = online.distinctUntilChanged().filter { it }.map { }
                merge(flowOf(Unit), comeBack, retries).collect {
                    if (loaded) return@collect
                    try {
                        current.value = source()
                        loaded = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Tried again on the next trigger.
                    }
                }
            }
        }
    }

    /** Loads the list again if the last attempt failed. */
    fun retry() {
        retries.tryEmit(Unit)
    }
}

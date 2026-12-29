package dev.jellyfinrust.client.ui.components

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.isServersWord
import dev.jellyfinrust.client.ui.navigation.LoadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.io.IOException

/** What a refresh ends with when the server doesn't answer the check before it. */
internal fun unreachable() = ApiException.Network(IOException("No answer"))

/**
 * What one screen shows: the copy saved on the device at once, when there is one, then the
 * server's answer in its place. A failure leaves what is shown; it is an error on screen only when
 * there is nothing to show, or only the saved copy of what the server says is gone or moved
 * ([isServersWord]). A newer load replaces one still on its way.
 */
class SavedFirst<T : Any>(
    private val scope: CoroutineScope,
    private val saved: suspend () -> T?,
    private val fromServer: suspend () -> T,
    /** Runs before a refresh; waits for a playback stop report still on its way to the server. */
    private val beforeRefresh: suspend () -> Unit,
    /** Asks the server whether it is there, whatever is known about it. Must not hang. */
    private val checkServer: suspend () -> Boolean,
    private val errorMessage: String,
) {
    private val current = MutableStateFlow<Loadable<T>>(Loadable.Opening)
    val state: StateFlow<Loadable<T>> = current.asStateFlow()
    private val pulled = MutableStateFlow(false)
    /** The user's own refresh is running. */
    val refreshing: StateFlow<Boolean> = pulled.asStateFlow()
    private val lastLoad = MutableStateFlow(LoadStatus.Loading)
    /** How the last load stands. Failed also when it failed with an earlier or saved copy on screen: it is made again once the server is back. */
    val status: StateFlow<LoadStatus> = lastLoad.asStateFlow()
    private var job: Job? = null
    /** What is shown is the saved copy, not an answer this screen got. */
    private var onlySaved = true

    fun load() = start {}

    /** The user's Retry on an error: checks the server first, which is not asked again for saved things while it is known to be offline. */
    fun retry() = start { if (!checkServer()) throw unreachable() }

    /** Loads again after playback, once its stop report is in. */
    fun loadAfterPlayback() = start { beforeRefresh() }

    /** The user asks for a refresh. [reached] runs once the server has answered the check. */
    fun refresh(reached: () -> Unit = {}) {
        if (pulled.value) return
        pulled.value = true
        start {
            if (!checkServer()) throw unreachable()
            reached()
            beforeRefresh()
        }.invokeOnCompletion { pulled.value = false } // however it ends, also when another load replaces it
    }

    private fun start(before: suspend () -> Unit): Job {
        job?.cancel()
        if (current.value !is Loadable.Ready) current.value = Loadable.Opening
        lastLoad.value = LoadStatus.Loading
        return scope.launch {
            try {
                if (current.value !is Loadable.Ready) current.value = saved()?.let { Loadable.Ready(it) } ?: Loadable.Loading
                before()
                current.value = Loadable.Ready(fromServer())
                onlySaved = false
                lastLoad.value = LoadStatus.Loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current.value !is Loadable.Ready || (onlySaved && e.isServersWord() && checkServer())) current.value = Loadable.Failed(e.message ?: errorMessage)
                lastLoad.value = LoadStatus.Failed
            }
        }.also { job = it }
    }
}

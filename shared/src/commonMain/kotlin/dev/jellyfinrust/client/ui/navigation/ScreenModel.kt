package dev.jellyfinrust.client.ui.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

/** How a screen's loading stands, for loading it again by itself (see [ScreenModel.onServerBack]). */
enum class LoadStatus { Loading, Failed, Loaded }

/** State and logic of one screen. Lives as long as its back-stack entry. */
abstract class ScreenModel(context: CoroutineContext = Dispatchers.Main) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + context)

    /** Null for a screen that loads nothing from the server, or recovers in its own way. */
    protected open val loadStatus: Flow<LoadStatus>? get() = null

    /** Loads again what failed, and only that. */
    protected open fun retryFailed() {}

    /** Conflated, so the server coming back during a retry is kept, not dropped. */
    private val serverBacks = Channel<Unit>(Channel.CONFLATED)
    private var recovery: Job? = null

    /**
     * The server can be reached again: what failed is loaded again, and so is a load still on its
     * way if it fails (it may hang on a dead connection). What is on screen already stays. A server
     * that comes back only to fail again is asked after a growing wait (5 s, doubling up to 5 min).
     */
    fun onServerBack() {
        val status = loadStatus ?: return
        serverBacks.trySend(Unit)
        if (recovery == null) recovery = scope.launch { recover(status) }
    }

    private suspend fun recover(status: Flow<LoadStatus>) {
        suspend fun failed() = status.first { it != LoadStatus.Loading } == LoadStatus.Failed
        var wait = 0L
        for (back in serverBacks) {
            if (!failed()) continue
            delay(wait)
            if (!failed()) continue // the user's own retry worked meanwhile
            retryFailed()
            wait = if (failed()) (wait * 2).coerceIn(FIRST_RETRY_MS, MAX_RETRY_MS) else 0L
        }
    }

    open fun dispose() {
        scope.cancel()
    }

    private companion object {
        const val FIRST_RETRY_MS = 5_000L
        const val MAX_RETRY_MS = 300_000L
    }
}

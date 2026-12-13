package dev.jellyfinrust.client.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/**
 * Runs playback reports one after another, in the order they were made, across every player, so
 * one playback's stop report never reaches the server after the next playback's start. Each job
 * waits for the one before; nothing runs while the queue is idle. Enqueue from the main thread;
 * [flush] works from any thread.
 */
class ReportQueue(private val scope: CoroutineScope) {
    @Volatile
    private var tail: Job? = null

    fun enqueue(work: suspend () -> Unit) {
        val previous = tail
        tail = scope.launch {
            previous?.join()
            work()
        }
    }

    /** Waits until every report so far has been handled. */
    suspend fun flush() {
        tail?.join()
    }
}

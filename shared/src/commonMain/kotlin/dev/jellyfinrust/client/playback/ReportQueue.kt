package dev.jellyfinrust.client.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Runs playback reports one after another, in the order they were made, across every player, so
 * one playback's stop report never reaches the server after the next playback's start. Each job
 * waits for the one before; nothing runs while the queue is idle.
 *
 * A report made `replaceable` (a progress report) that is still waiting at the end of the queue is
 * replaced by the next report for the same playback, so a stalled server can't pile them up behind
 * the stop report. Other reports (start, stop) are never replaced or dropped.
 *
 * Enqueue from the main thread; [flush] works from any thread.
 */
@OptIn(ExperimentalAtomicApi::class)
class ReportQueue(private val scope: CoroutineScope) {
    private class Pending(val work: suspend () -> Unit, val replaceable: Boolean)

    /** One place in the queue; its job takes [pending] when it starts, so it can't be replaced after. */
    private class Slot(val key: Any?, pending: Pending) {
        val pending = AtomicReference<Pending?>(pending)
        lateinit var job: Job
    }

    @Volatile
    private var tail: Slot? = null

    fun enqueue(work: suspend () -> Unit) = enqueue(key = null, replaceable = false, work = work)

    /** [key] identifies the playback; see the class comment for [replaceable]. */
    fun enqueue(key: Any?, replaceable: Boolean = false, work: suspend () -> Unit) {
        val next = Pending(work, replaceable)
        val last = tail
        if (key != null && last != null && last.key == key) {
            val waiting = last.pending.load()
            if (waiting != null && waiting.replaceable && last.pending.compareAndSet(waiting, next)) return
        }
        val slot = Slot(key, next)
        val previous = last?.job
        slot.job = scope.launch {
            previous?.join()
            slot.pending.exchange(null)?.work?.invoke()
        }
        tail = slot
    }

    /** Waits until every report so far has been handled. */
    suspend fun flush() {
        tail?.job?.join()
    }
}

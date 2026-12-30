package dev.jellyfinrust.client.ui.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A countdown on the wall clock ([clock], in ms): [onExpired] runs once when the time set with
 * [start] has passed, and is told whether that was noticed late (by more than [CHECK_MS]): the device
 * slept or the app was suspended meanwhile, or the clock was set forward. It runs whatever playback does meanwhile, and a new [start] replaces the
 * running one. It ends with [scope], the player's: closed by the user or at the end of its playback,
 * it leaves nothing to stop. [deadlineMs] changes only when the timer is set, cancelled or expires, so the screen
 * shows the remaining time from it without this model updating every second.
 */
class SleepTimer(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val onExpired: suspend (late: Boolean) -> Unit,
) {
    companion object {
        /** The longest a wait goes without looking at the clock: delay() doesn't count the time a device is in deep sleep. */
        const val CHECK_MS = 10_000L
    }

    private val deadline = MutableStateFlow<Long?>(null)
    val deadlineMs: StateFlow<Long?> = deadline.asStateFlow()
    private var job: Job? = null

    fun start(durationMs: Long) {
        job?.cancel()
        val end = clock() + durationMs
        deadline.value = end
        job = scope.launch {
            // Short steps, so a device that slept through the deadline notices it within one step of waking.
            while (true) {
                val left = end - clock()
                if (left <= 0) break
                delay(left.coerceAtMost(CHECK_MS))
            }
            deadline.value = null
            val late = clock() - end > CHECK_MS
            // Not inside this job: setting the timer again meanwhile must not cut the stop short.
            scope.launch { onExpired(late) }
        }
    }

    /**
     * Cancels a timer whose time has passed without it having noticed yet (the device slept, say): the user starts something
     * now, and it isn't meant for that.
     */
    fun cancelOverdue() {
        if (deadline.value?.let { it <= clock() } == true) cancel()
    }

    fun cancel() {
        job?.cancel()
        job = null
        deadline.value = null
    }
}

/** The choices of the sleep menu, in minutes. */
val SLEEP_TIMER_MINUTES = listOf(30, 60, 120, 180, 240)

fun sleepOptionLabel(minutes: Int): String =
    if (minutes % 60 == 0) (minutes / 60).let { if (it == 1) "1 hour" else "$it hours" } else "$minutes minutes"

/** "1h 29m", "30m" or "45s": rounded up, so it never shows 0 while there is time left. */
fun formatSleepRemaining(ms: Long): String {
    if (ms < 60_000) return "${(ms.coerceAtLeast(0) + 999) / 1000}s"
    val minutes = (ms + 59_999) / 60_000
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0L -> "${m}m"
        m == 0L -> "${h}h"
        else -> "${h}h ${m}m"
    }
}

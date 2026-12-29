package dev.jellyfinrust.client.player.mpv

import kotlin.concurrent.Volatile

/**
 * Whether the last skip (a seek by a distance) or seek was made to the end of the file or close to it.
 *
 * A skip that lands near the end is made as a seek to its target: mpv takes a relative one to the next keyframe, and with none
 * left it runs into the end, where it only pauses (0.34), or says that it ended and goes back to an earlier picture (later versions). After a seek to the end made while paused, mpv may not tell of the
 * end, so the player has to ask. It must not ask after a seek into the middle: when the connection is lost, mpv ends up paused
 * at the end of the file wherever the seek was going.
 *
 * Skips are counted from the last one's target when that was made just before, since mpv may still be on its way there.
 */
class MpvSkips {
    private var targetMs: Long? = null
    private var madeAtMs = 0L

    /** Read on the event thread, set on the command thread. */
    @Volatile
    var toTheEnd = false
        private set

    /** The position to seek to instead, when the skip goes close to the end, where no keyframe may follow. */
    fun onSkip(positionMs: Long?, deltaMs: Long, durationMs: Long?, nowMs: Long): Long? {
        val from = targetMs?.takeIf { nowMs - madeAtMs < BURST_MS } ?: positionMs
        val target = if (from != null && durationMs != null && durationMs > 0) (from + deltaMs).coerceIn(0, durationMs) else null
        targetMs = target
        madeAtMs = nowMs
        toTheEnd = target != null && isAtTheEnd(target, durationMs)
        return target?.takeIf { toTheEnd || (durationMs ?: 0) - it < KEYFRAMES_MS }
    }

    /** A seek to a position. */
    fun onSeek(positionMs: Long, durationMs: Long?, nowMs: Long) {
        targetMs = positionMs
        madeAtMs = nowMs
        toTheEnd = isAtTheEnd(positionMs, durationMs)
    }

    private fun isAtTheEnd(targetMs: Long, durationMs: Long?) = durationMs != null && durationMs > 0 && targetMs * 10 >= durationMs * 9

    /** A file was opened. */
    fun forget() {
        targetMs = null
        toTheEnd = false
    }

    private companion object {
        const val BURST_MS = 1_000L

        /** Longer than keyframes are usually apart. A skip that ends before the last tenth, and further from the end than this, stays one to a keyframe, which is quicker. */
        const val KEYFRAMES_MS = 30_000L
    }
}

package dev.jellyfinrust.client.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The most the connection can stream, as the web measures it: time a download from the server's
 * bitrate test and use 70% of the speed. Measured once and kept, not before every play; a failed
 * test (a server without one) gives [DEFAULT_BITRATE] for a short while.
 *
 * [download] fetches that many bytes and returns how many arrived; [now] is a monotonic clock in ms.
 */
class StreamingBitrate(
    private val download: suspend (sizeBytes: Int) -> Long,
    private val now: () -> Long,
    /** Where a measurement runs when [limitWithin] is used: it goes on after the caller stops waiting, so its result is kept for the next play. */
    private val scope: CoroutineScope? = null,
) {
    private class Entry(val bitrate: Long, val expiresAt: Long)

    private val entries = HashMap<String, Entry>()

    /** The kept limit of [owner], or null when there is none (or it has run out). */
    fun cachedFor(owner: String): Long? = entries[owner]?.takeIf { it.expiresAt > now() }?.bitrate

    private val running = HashMap<String, Deferred<Long>>()

    /**
     * [limit], but a caller waits at most [waitMs] (and then gets [DEFAULT_BITRATE]): the measurement runs in [scope] and
     * finishes anyway, so a link too slow to wait for is measured once and the result is used by the next play.
     */
    suspend fun limitWithin(owner: String, waitMs: Long): Long {
        cachedFor(owner)?.let { return it }
        val measuring = running[owner]?.takeIf { it.isActive } ?: (scope ?: return limit(owner)).async { limit(owner) }.also { running[owner] = it }
        return withTimeoutOrNull(waitMs) { measuring.await() } ?: DEFAULT_BITRATE
    }

    /** The limit in bit/s for [owner] (a server and user), measured when there is no fresh one. */
    suspend fun limit(owner: String): Long {
        entries[owner]?.takeIf { it.expiresAt > now() }?.let { return it.bitrate }
        val measured = measure()
        entries[owner] = if (measured != null) {
            Entry((measured * SHARE_PERCENT / 100).coerceIn(MIN_BITRATE, MAX_BITRATE), now() + KEEP_MS)
        } else {
            Entry(DEFAULT_BITRATE, now() + RETRY_AFTER_FAILURE_MS)
        }
        return entries.getValue(owner).bitrate
    }

    /** bit/s of the last download, or null when the test fails. A fast link is asked again with more bytes, as a short one says little. */
    private suspend fun measure(): Long? {
        var size = FIRST_SIZE
        while (true) {
            val start = now()
            val bytes = try {
                download(size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return null
            }
            val elapsed = (now() - start).coerceAtLeast(1)
            val rate = bytes * 8 * 1000 / elapsed
            if (bytes <= 0) return null
            // Long enough, big enough, or cut short (what arrived over the time it took is what the link does): no more asking.
            if (elapsed >= TRUSTED_MS || size >= MAX_SIZE || bytes < size) return rate
            size = (size * 4).coerceAtMost(MAX_SIZE)
        }
    }

    companion object {
        /** What the web allows at most (120 Mbit/s), also what a failed test assumes: nothing is transcoded for a bitrate nobody could measure. */
        const val MAX_BITRATE = 120_000_000L
        const val DEFAULT_BITRATE = MAX_BITRATE
        const val MIN_BITRATE = 500_000L
        private const val SHARE_PERCENT = 70
        private const val FIRST_SIZE = 500_000
        private const val MAX_SIZE = 4_000_000
        private const val TRUSTED_MS = 300L
        private const val KEEP_MS = 20 * 60_000L
        private const val RETRY_AFTER_FAILURE_MS = 60_000L
    }
}

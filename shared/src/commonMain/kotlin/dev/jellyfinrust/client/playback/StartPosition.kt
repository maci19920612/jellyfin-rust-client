package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.db.PlaybackPositionEntity
import kotlin.time.Instant

private const val TICKS_PER_MS = 10_000L

/**
 * Where a streamed item resumes, and what the details "Resume" button shows: the server's
 * position, whatever its played flag. Rewatching a played item and stopping partway keeps both;
 * finishing resets the position to 0 (the server does it, and so does [PlaybackReporter]).
 */
fun resumePositionMs(server: UserItemDataDto?): Long =
    ((server?.playbackPositionTicks ?: 0) / TICKS_PER_MS).coerceAtLeast(0)

/** Whether an item has a resume point, which is what a "Restart" (play from 0:00) offers to leave. */
fun canRestart(server: UserItemDataDto?): Boolean = resumePositionMs(server) > 0

/**
 * Where to start: the newer of the local and the server's position. The local one wins when it
 * changed after the server's `LastPlayedDate`, or when the server has no date. Like
 * [resumePositionMs], the played flag doesn't matter: a finished item's position is already 0.
 */
fun chooseStartPositionMs(local: PlaybackPositionEntity?, server: UserItemDataDto?): Long {
    val serverDate = server?.lastPlayedDate?.let(::parseInstantMs)
    return if (local != null && (serverDate == null || local.updatedAt > serverDate)) {
        (local.positionTicks / TICKS_PER_MS).coerceAtLeast(0)
    } else {
        resumePositionMs(server)
    }
}

/** Epoch milliseconds of an ISO-8601 date-time with an offset; null when it doesn't parse. */
internal fun parseInstantMs(text: String): Long? = try {
    Instant.parse(text).toEpochMilliseconds()
} catch (_: IllegalArgumentException) {
    null
}

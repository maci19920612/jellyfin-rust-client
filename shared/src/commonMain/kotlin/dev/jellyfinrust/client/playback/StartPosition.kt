package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.db.PlaybackPositionEntity
import kotlin.time.Instant

private const val TICKS_PER_MS = 10_000L

/**
 * Where to start: the newer of the local and the server's position. The local one wins when it
 * changed after the server's `LastPlayedDate`, or when the server has no date. A played item
 * starts from the beginning.
 */
fun chooseStartPositionMs(local: PlaybackPositionEntity?, server: UserItemDataDto?): Long {
    val serverDate = server?.lastPlayedDate?.let(::parseInstantMs)
    val (ticks, played) = when {
        local != null && (serverDate == null || local.updatedAt > serverDate) -> local.positionTicks to local.played
        server != null -> server.playbackPositionTicks to server.played
        else -> return 0
    }
    return if (played) 0 else (ticks / TICKS_PER_MS).coerceAtLeast(0)
}

/** Epoch milliseconds of an ISO-8601 date-time with an offset; null when it doesn't parse. */
internal fun parseInstantMs(text: String): Long? = try {
    Instant.parse(text).toEpochMilliseconds()
} catch (_: IllegalArgumentException) {
    null
}

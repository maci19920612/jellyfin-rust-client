package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.MediaSegmentDto

/** What a segment of a file is, by the server's name for it ([wire]). Any other name is a kind this app doesn't know, which it leaves out. */
enum class SegmentKind(val wire: String) {
    Intro("Intro"),
    Credits("Outro"),
    Recap("Recap"),
    Preview("Preview"),
    Commercial("Commercial"),
}

/** What the player does with a kind of segment. */
enum class SegmentAction { Button, Skip, Nothing }

/** As in the web player. */
fun defaultAction(kind: SegmentKind): SegmentAction = when (kind) {
    SegmentKind.Intro, SegmentKind.Credits -> SegmentAction.Button
    SegmentKind.Recap, SegmentKind.Preview, SegmentKind.Commercial -> SegmentAction.Nothing
}

/** A part of the file that can be skipped, from [startMs] to [endMs] of it. */
data class MediaSegment(val kind: SegmentKind, val startMs: Long, val endMs: Long)

/**
 * The segments of a server's answer that mean something here, by their start. Those of one kind that overlap or touch (found by two
 * of the server's providers, say) are one: skipping the first would otherwise leave a moment of the second.
 */
fun mediaSegments(answer: List<MediaSegmentDto>): List<MediaSegment> {
    val known = answer.mapNotNull { dto ->
        val kind = SegmentKind.entries.firstOrNull { it.wire.equals(dto.type, ignoreCase = true) } ?: return@mapNotNull null
        MediaSegment(kind, (dto.startTicks / TICKS_PER_MS).coerceAtLeast(0), dto.endTicks / TICKS_PER_MS).takeIf { it.endMs > it.startMs }
    }
    val joined = mutableListOf<MediaSegment>()
    for (segment in known.sortedBy { it.startMs }) {
        val at = joined.indexOfLast { it.kind == segment.kind && it.endMs >= segment.startMs }
        if (at < 0) joined += segment else joined[at] = joined[at].copy(endMs = maxOf(joined[at].endMs, segment.endMs))
    }
    return joined
}

private const val TICKS_PER_MS = 10_000L

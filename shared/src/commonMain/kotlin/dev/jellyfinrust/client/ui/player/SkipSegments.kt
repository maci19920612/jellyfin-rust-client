package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.playback.MediaSegment
import dev.jellyfinrust.client.playback.SegmentAction
import dev.jellyfinrust.client.playback.SegmentKind

/** A segment that can be skipped now, which goes on at [toMs]. */
data class Skippable(
    val segment: MediaSegment,
    val toMs: Long,
    /** Nothing worth playing comes after it: skipping it ends the playback, as if it had been played to its end. */
    val endsPlayback: Boolean,
)

/**
 * What can be skipped at [positionMs] of a file [durationMs] long (0: not known), by what [action] says of each kind. Of segments that
 * overlap it is the one that began first, for as long as it lasts, so the offer changes only when that one is over or skipped.
 * A segment is cut to the file's length, and one shorter than [MIN_BUTTON_MS] is let pass: its button would be gone before it is pressed.
 */
fun skippableAt(segments: List<MediaSegment>, positionMs: Long, durationMs: Long, action: (SegmentKind) -> SegmentAction): Skippable? {
    val length = if (durationMs > 0) durationMs else Long.MAX_VALUE
    return segments
        .filter { positionMs >= it.startMs && positionMs < minOf(it.endMs, length) }
        .filter { minOf(it.endMs, length) - it.startMs >= MIN_BUTTON_MS && action(it.kind) == SegmentAction.Button }
        .minByOrNull { it.startMs }
        ?.let { Skippable(it, toMs = minOf(it.endMs, length), endsPlayback = durationMs > 0 && it.endMs >= durationMs - END_MARGIN_MS) }
}

/** The button the screen shows to skip what plays. */
data class SkipPrompt(
    val kind: SegmentKind,
    /** Skipping it goes on with the next episode at once. */
    val toNextEpisode: Boolean = false,
)

val SkipPrompt.label: String get() = when {
    toNextEpisode -> "Next episode"
    else -> "Skip " + kind.noun
}

private val SegmentKind.noun: String get() = when (this) {
    SegmentKind.Intro -> "intro"
    SegmentKind.Credits -> "credits"
    SegmentKind.Recap -> "recap"
    SegmentKind.Preview -> "preview"
    SegmentKind.Commercial -> "commercial"
}

private const val MIN_BUTTON_MS = 3_000L

/** A segment that ends this close to the file's end reaches it. */
private const val END_MARGIN_MS = 5_000L

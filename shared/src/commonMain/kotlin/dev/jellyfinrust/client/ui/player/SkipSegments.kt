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
    /** It is skipped without a button. */
    val automatic: Boolean = false,
)

/**
 * What can be skipped at [positionMs] of a file [durationMs] long (0: not known), by what [action] says of each kind. Of segments that
 * overlap it is the one that began first, for as long as it lasts, so the offer changes only when that one is over or skipped; one that is skipped
 * automatically comes before any button. Automatically it goes once: those in [done] (skipped already, or the user went back into them) have the button then.
 * A segment is cut to the file's length. One shorter than [MIN_BUTTON_MS] has no button, which would be gone before it is pressed, and one
 * shorter than [MIN_SKIP_MS] is let pass.
 */
fun skippableAt(
    segments: List<MediaSegment>,
    positionMs: Long,
    durationMs: Long,
    action: (SegmentKind) -> SegmentAction,
    done: List<MediaSegment> = emptyList(),
): Skippable? {
    val fileEnd = if (durationMs > 0) durationMs else Long.MAX_VALUE
    fun end(segment: MediaSegment) = minOf(segment.endMs, fileEnd)
    fun firstOf(minMs: Long, wanted: (MediaSegment) -> Boolean) = segments
        .filter { positionMs >= it.startMs && positionMs < end(it) && end(it) - it.startMs >= minMs && wanted(it) }
        .minByOrNull { it.startMs }
    val automatic = firstOf(MIN_SKIP_MS) { action(it.kind) == SegmentAction.Skip && done.none(it::sameAs) }
    val segment = automatic ?: firstOf(MIN_BUTTON_MS) { action(it.kind) != SegmentAction.Nothing } ?: return null
    return Skippable(segment, end(segment), endsPlayback = durationMs > 0 && segment.endMs >= durationMs - END_MARGIN_MS, automatic = automatic != null)
}

/** The same part of the file, maybe with other times: the server may have looked again since. */
private fun MediaSegment.sameAs(other: MediaSegment) = kind == other.kind && startMs < other.endMs && other.startMs < endMs

/** What the screen shows about skipping: the button that skips what plays, or that it was skipped. */
data class SkipPrompt(
    val kind: SegmentKind,
    /** Skipping it goes on with the next episode at once. */
    val toNextEpisode: Boolean = false,
    /** It was skipped automatically a moment ago, which can be undone. */
    val done: Boolean = false,
)

val SkipPrompt.label: String get() = when {
    done -> kind.noun.replaceFirstChar(Char::uppercase) + " skipped"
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
private const val MIN_SKIP_MS = 1_000L

/** A segment that ends this close to the file's end reaches it. */
private const val END_MARGIN_MS = 5_000L

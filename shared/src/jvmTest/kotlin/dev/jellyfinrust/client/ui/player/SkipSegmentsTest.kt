package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.playback.MediaSegment
import dev.jellyfinrust.client.playback.SegmentAction
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.playback.defaultAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkipSegmentsTest {
    private val intro = MediaSegment(SegmentKind.Intro, 10_000, 40_000)
    private val credits = MediaSegment(SegmentKind.Credits, 500_000, 560_000)
    private val length = 600_000L

    private fun at(positionMs: Long, vararg segments: MediaSegment, durationMs: Long = length, action: (SegmentKind) -> SegmentAction = { SegmentAction.Button }) =
        skippableAt(segments.toList(), positionMs, durationMs, action)

    @Test
    fun aSegmentCanBeSkippedFromItsStartUntilItsEnd() {
        for (outside in listOf(0L, 9_999L, 40_000L, 300_000L)) assertNull(at(outside, intro, credits), "$outside")
        for (inside in listOf(10_000L, 25_000L, 39_999L)) assertEquals(Skippable(intro, toMs = 40_000, endsPlayback = false), at(inside, intro, credits))
    }

    @Test
    fun withoutAnythingElseIntrosAndCreditsHaveAButtonAndTheOthersNothing() {
        assertEquals(setOf(SegmentKind.Intro, SegmentKind.Credits), SegmentKind.entries.filter { defaultAction(it) == SegmentAction.Button }.toSet())
        assertNull(at(20_000, intro, action = { SegmentAction.Nothing }))
    }

    @Test
    fun aSegmentUnderThreeSecondsHasNoButton() {
        assertNull(at(1_000, MediaSegment(SegmentKind.Intro, 0, 2_999)))
        assertEquals(3_000, at(1_000, MediaSegment(SegmentKind.Intro, 0, 3_000))?.toMs)
        assertNull(at(length - 1_000, MediaSegment(SegmentKind.Intro, length - 2_000, length + 60_000))) // what the file has of it counts
    }

    @Test
    fun aSegmentIsCutToTheFile() {
        assertEquals(length, at(590_000, MediaSegment(SegmentKind.Credits, 580_000, length + 30_000))?.toMs)
        assertNull(at(length + 1_000, MediaSegment(SegmentKind.Credits, length, length + 30_000)))
    }

    @Test
    fun withTheLengthNotKnownASegmentStillCountsButNeverEndsThePlayback() {
        assertEquals(Skippable(credits, toMs = 560_000, endsPlayback = false), at(510_000, credits, durationMs = 0))
    }

    @Test
    fun creditsThatEndUpToFiveSecondsBeforeTheFileEndThePlayback() {
        fun ends(endMs: Long) = at(510_000, credits.copy(endMs = endMs))!!.endsPlayback
        assertTrue(ends(length))
        assertTrue(ends(length + 10_000))
        assertTrue(ends(length - 5_000))
        assertFalse(ends(length - 5_001)) // a scene follows
    }

    @Test
    fun ofOverlappingSegmentsTheOneThatBeganFirstCountsUntilItIsOver() {
        val recap = MediaSegment(SegmentKind.Recap, 30_000, 55_000)
        for (order in listOf(arrayOf(intro, recap), arrayOf(recap, intro))) {
            assertEquals(intro, at(35_000, *order)?.segment)
            assertEquals(recap, at(40_000, *order)?.segment) // where skipping the first goes on
            assertNull(at(55_000, *order))
        }
        // One that has no button is no reason to hide the other's.
        assertEquals(recap, at(35_000, intro, recap, action = { if (it == SegmentKind.Intro) SegmentAction.Nothing else SegmentAction.Button })?.segment)
    }

    @Test
    fun theButtonSaysWhatItSkipsOrThatTheNextEpisodeFollows() {
        assertEquals(
            listOf("Skip intro", "Skip credits", "Skip recap", "Skip preview", "Skip commercial"),
            listOf(SegmentKind.Intro, SegmentKind.Credits, SegmentKind.Recap, SegmentKind.Preview, SegmentKind.Commercial).map { SkipPrompt(it).label },
        )
        assertEquals("Intro skipped", SkipPrompt(SegmentKind.Intro, done = true).label)
        assertEquals("Next episode", SkipPrompt(SegmentKind.Credits, toNextEpisode = true).label)
    }

    @Test
    fun whatIsSkippedAutomaticallyGoesOnceAndHasTheButtonAfterThat() {
        fun auto(done: List<MediaSegment>) = skippableAt(listOf(intro), 20_000, length, { SegmentAction.Skip }, done)
        assertEquals(Skippable(intro, toMs = 40_000, endsPlayback = false, automatic = true), auto(emptyList()))
        assertEquals(false, auto(listOf(intro))?.automatic)
        // The server has looked again since, and found it a moment later.
        assertEquals(false, auto(listOf(intro.copy(startMs = 10_400, endMs = 40_200)))?.automatic)
        assertEquals(true, auto(listOf(intro.copy(kind = SegmentKind.Recap)))?.automatic)
    }

    @Test
    fun aSegmentOfOneSecondIsSkippedAutomaticallyAndAShorterOneIsNot() {
        fun auto(endMs: Long) = skippableAt(listOf(MediaSegment(SegmentKind.Commercial, 0, endMs)), 500, length, { SegmentAction.Skip })
        assertEquals(1_000, auto(1_000)?.toMs)
        assertNull(auto(999))
    }

    @Test
    fun whatIsSkippedAutomaticallyComesBeforeAButton() {
        val commercial = MediaSegment(SegmentKind.Commercial, 15_000, 30_000)
        val action = { kind: SegmentKind -> if (kind == SegmentKind.Commercial) SegmentAction.Skip else SegmentAction.Button }
        fun at(positionMs: Long, done: List<MediaSegment> = emptyList()) = skippableAt(listOf(intro, commercial), positionMs, length, action, done)?.segment
        assertEquals(intro, at(14_000))
        assertEquals(commercial, at(15_000))
        assertEquals(intro, at(15_000, done = listOf(commercial)))
        assertEquals(intro, at(30_000))
    }
}

package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.MediaSegmentDto
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaSegmentsTest {
    private fun dto(type: String, startS: Long, endS: Long) = MediaSegmentDto(type, startS * 10_000_000, endS * 10_000_000)

    @Test
    fun everyKindIsReadInTheOrderTheyPlay() {
        assertEquals(
            listOf(
                MediaSegment(SegmentKind.Recap, 0, 10_000), MediaSegment(SegmentKind.Intro, 10_000, 40_000), MediaSegment(SegmentKind.Commercial, 300_000, 330_000),
                MediaSegment(SegmentKind.Credits, 500_000, 560_000), MediaSegment(SegmentKind.Preview, 560_000, 590_000),
            ),
            mediaSegments(listOf(dto("Outro", 500, 560), dto("Preview", 560, 590), dto("Commercial", 300, 330), dto("Intro", 10, 40), dto("Recap", 0, 10))),
        )
    }

    @Test
    fun anUnknownKindAndASegmentThatEndsBeforeItBeginsAreLeftOut() {
        assertEquals(emptyList(), mediaSegments(listOf(dto("Unknown", 0, 10), dto("Chapter", 0, 10), dto("", 0, 10), dto("Intro", 20, 10), dto("Intro", 20, 20))))
    }

    @Test
    fun segmentsOfOneKindThatOverlapOrTouchAreOne() {
        assertEquals(
            listOf(MediaSegment(SegmentKind.Intro, 0, 65_000), MediaSegment(SegmentKind.Recap, 30_000, 70_000), MediaSegment(SegmentKind.Intro, 80_000, 90_000)),
            mediaSegments(listOf(dto("Intro", 0, 60), dto("Recap", 30, 70), dto("Intro", 1, 61), dto("Intro", 61, 65), dto("Intro", 80, 90))),
        )
    }
}

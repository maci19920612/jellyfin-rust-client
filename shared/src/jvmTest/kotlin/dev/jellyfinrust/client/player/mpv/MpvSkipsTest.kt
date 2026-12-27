package dev.jellyfinrust.client.player.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MpvSkipsTest {
    private val skips = MpvSkips()

    @Test
    fun aSkipPastTheEndOrCloseToItIsToTheEnd() {
        assertEquals(100_000, skips.onSkip(80_000, 30_000, 100_000, nowMs = 0)) // where to seek instead
        assertTrue(skips.toTheEnd)
        assertEquals(95_000, skips.onSkip(65_000, 30_000, 100_000, nowMs = 60_000))
        assertTrue(skips.toTheEnd)
    }

    @Test
    fun aSkipInTheMiddleOrBackIsNot() {
        assertNull(skips.onSkip(20_000, 30_000, 100_000, nowMs = 0)) // stays a skip
        assertFalse(skips.toTheEnd)
        skips.onSkip(99_000, -10_000, 100_000, nowMs = 60_000)
        assertFalse(skips.toTheEnd)
    }

    @Test
    fun aSkipNearTheEndIsASeekThoughNotToTheEnd() {
        assertEquals(25_000, skips.onSkip(15_000, 10_000, 30_000, nowMs = 0)) // no keyframe may follow
        assertFalse(skips.toTheEnd)
    }

    @Test
    fun aBurstOfSkipsCountsFromTheLastOne() {
        repeat(3) { skips.onSkip(5_000, 30_000, 100_000, nowMs = it * 200L) } // mpv still says 5 s
        assertTrue(skips.toTheEnd)
        skips.onSkip(5_000, 30_000, 100_000, nowMs = 10_000) // much later: it is at 5 s
        assertFalse(skips.toTheEnd)
    }

    @Test
    fun aSeekToTheEndIsToTheEndAndOneIntoTheMiddleIsNot() {
        skips.onSeek(100_000, 100_000, nowMs = 0)
        assertTrue(skips.toTheEnd)
        skips.onSeek(70_000, 100_000, nowMs = 100)
        assertFalse(skips.toTheEnd)
        skips.onSkip(5_000, 30_000, 100_000, nowMs = 200) // from where the seek is going
        assertTrue(skips.toTheEnd)
        skips.onSeek(100_000, null, nowMs = 300)
        assertFalse(skips.toTheEnd)
    }

    @Test
    fun anotherFileForgetsIt() {
        skips.onSkip(80_000, 30_000, 100_000, nowMs = 0)
        skips.forget()
        assertFalse(skips.toTheEnd)
        skips.onSkip(5_000, 10_000, 100_000, nowMs = 100) // and counts from where the player is
        assertFalse(skips.toTheEnd)
    }

    @Test
    fun anUnknownLengthOrPositionSaysNothing() {
        skips.onSkip(5_000, 30_000, null, nowMs = 0)
        assertFalse(skips.toTheEnd)
        skips.onSkip(null, 30_000, 20_000, nowMs = 0)
        assertFalse(skips.toTheEnd)
        assertNull(skips.onSkip(0, 30_000, 0, nowMs = 0))
        assertFalse(skips.toTheEnd)
    }
}

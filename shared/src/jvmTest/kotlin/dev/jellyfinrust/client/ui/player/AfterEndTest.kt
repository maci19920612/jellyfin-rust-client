package dev.jellyfinrust.client.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AfterEndTest {
    private val next = EpisodeLink("e2", "S1:E2")

    @Test
    fun theNextEpisodePlays() {
        for (retried in listOf(false, true)) assertEquals(AfterEnd.PlayNext(next), afterEnd(NextEpisode.Found(next), retried, cutShort = false))
    }

    @Test
    fun withNothingToFollowThePlayerIsLeft() {
        for (retried in listOf(false, true)) assertEquals(AfterEnd.Leave, afterEnd(NextEpisode.Found(null), retried, cutShort = false))
    }

    @Test
    fun aLookupOnItsWayIsWaitedFor() {
        for (retried in listOf(false, true)) assertEquals(AfterEnd.Wait, afterEnd(NextEpisode.LookingUp, retried, cutShort = false))
    }

    @Test
    fun aFailedLookupIsMadeOnceMore() {
        assertEquals(AfterEnd.LookUpAgain, afterEnd(NextEpisode.Unknown, retried = false, cutShort = false))
        assertEquals(AfterEnd.Leave, afterEnd(NextEpisode.Unknown, retried = true, cutShort = false))
    }

    @Test
    fun aStreamThatWasCutShortStaysUnlessTheNextEpisodeIsKnown() {
        assertEquals(AfterEnd.Stay, afterEnd(NextEpisode.Found(null), retried = false, cutShort = true))
        assertEquals(AfterEnd.Stay, afterEnd(NextEpisode.Unknown, retried = true, cutShort = true))
        assertEquals(AfterEnd.Stay, afterEnd(NextEpisode.Unknown, retried = false, cutShort = true))
        assertEquals(AfterEnd.Stay, afterEnd(NextEpisode.LookingUp, retried = false, cutShort = true))
        assertEquals(AfterEnd.PlayNext(next), afterEnd(NextEpisode.Found(next), retried = false, cutShort = true))
    }

    @Test
    fun onlyAnEndWellBeforeAKnownLengthIsShort() {
        assertTrue(endedShort(12_000, 58_000))
        assertTrue(endedShort(53_999, 60_000))
        assertFalse(endedShort(54_000, 60_000))
        assertFalse(endedShort(60_000, 60_000))
        assertFalse(endedShort(12_000, 0)) // a length that isn't known says nothing
    }
}

package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.settings.AfterEpisode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AfterEndTest {
    private val next = EpisodeLink("e2", "S1:E2")

    /** With the setting as it is until the user changes it. */
    private fun afterEnd(next: NextEpisode, retried: Boolean, cutShort: Boolean) = afterEnd(next, retried, cutShort, AfterEpisode.PlayNext)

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
    fun askedForTheNextEpisodeIsAskedAboutOnceItIsKnown() {
        assertEquals(AfterEnd.Ask(next), afterEnd(NextEpisode.Found(next), retried = false, cutShort = false, AfterEpisode.Ask))
        assertEquals(AfterEnd.Stay, afterEnd(NextEpisode.Found(next), retried = false, cutShort = true, AfterEpisode.Ask)) // the user can go on where it stopped
        // Everything else is as when it plays by itself: there is no question without an episode to ask about.
        for (known in listOf(NextEpisode.Found(null), NextEpisode.LookingUp, NextEpisode.Unknown)) {
            for (retried in listOf(false, true)) for (cutShort in listOf(false, true)) {
                assertEquals(afterEnd(known, retried, cutShort), afterEnd(known, retried, cutShort, AfterEpisode.Ask), "$known $retried $cutShort")
            }
        }
    }

    @Test
    fun exitLeavesWhateverFollowsButNotInTheMiddle() {
        for (known in listOf(NextEpisode.Found(next), NextEpisode.Found(null), NextEpisode.LookingUp, NextEpisode.Unknown)) {
            assertEquals(AfterEnd.Leave, afterEnd(known, retried = false, cutShort = false, AfterEpisode.Exit))
            assertEquals(AfterEnd.Stay, afterEnd(known, retried = false, cutShort = true, AfterEpisode.Exit))
        }
    }

    @Test
    fun onlyPlayingOnAndALookupGoOnByThemselves() {
        for (then in listOf(AfterEnd.PlayNext(next), AfterEnd.Wait, AfterEnd.LookUpAgain)) assertTrue(then.goesOn, "$then")
        for (then in listOf(AfterEnd.Ask(next), AfterEnd.Leave, AfterEnd.Stay)) assertFalse(then.goesOn, "$then")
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

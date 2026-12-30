package dev.jellyfinrust.client.ui.library

import dev.jellyfinrust.client.testing.movie
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LibraryGroupsTest {
    private val items = (0 until 6).map { movie("m$it") }

    private fun rest(id: String, top: Int) = ShownPoster(id, LibraryCell.Rest, top)
    private fun available(id: String, top: Int) = ShownPoster(id, LibraryCell.Available, top)

    @Test
    fun withNothingAvailableTheListIsAsLoaded() {
        val groups = LibraryState(items).groups()
        assertEquals(LibraryGroups(emptyList(), items), groups)
        assertEquals(0, groups.restStart)
        assertEquals(6, groups.size)
    }

    @Test
    fun anAvailableItemIsShownOnceWhetherItsPageIsLoadedOrNot() {
        val groups = LibraryState(items, available = listOf(movie("m2"), movie("m90"))).groups()
        assertEquals(listOf("m2", "m90"), groups.available.map { it.id })
        assertEquals(listOf("m0", "m1", "m3", "m4", "m5"), groups.rest.map { it.id })
        assertEquals(4, groups.restStart) // two headings and two posters
        assertEquals(9, groups.size)
        // Its page lands: still only at the top.
        val later = LibraryState(items + movie("m90"), available = groups.available).groups()
        assertEquals(groups, later)
    }

    @Test
    fun theLoadedCopyOfAnAvailableItemIsShown() {
        val played = movie("m2", positionTicks = 60_000_000)
        val groups = LibraryState(listOf(movie("m1"), played), available = listOf(movie("m2"))).groups()
        assertEquals(listOf(played), groups.available)
    }

    @Test
    fun withEverythingAvailableThereIsNoSecondHeading() {
        val groups = LibraryState(items, available = items).groups()
        assertEquals(7, groups.size)
        assertEquals(emptyList(), groups.rest)
    }

    @Test
    fun goingOfflineKeepsTheFirstPosterThatStaysBelow() {
        val offline = LibraryState(items, available = listOf(movie("m2"), movie("m90"))).groups()
        // m2, first in view, moves to the top; m3 beside it stays where it is on screen.
        assertEquals(6 to -40, keptPlace(listOf(rest("m2", -40), rest("m3", -40), rest("m4", 200)), offline))
    }

    @Test
    fun goingOnlineKeepsWhatStaysOrElseFollowsTheItem() {
        val online = LibraryState(items).groups()
        assertEquals(0 to 300, keptPlace(listOf(available("m2", 0), rest("m0", 300)), online))
        assertEquals(2 to 10, keptPlace(listOf(available("m90", 10), available("m2", 10)), online)) // m90 isn't loaded
        assertNull(keptPlace(listOf(available("m90", 10)), online))
    }

    @Test
    fun aPosterDeletedFromTheGroupLeavesTheViewAlone() {
        val groups = LibraryState(items, available = listOf(movie("m2"))).groups()
        assertEquals(1 to -5, keptPlace(listOf(available("m1", -5), available("m2", -5), rest("m0", 300)), groups))
    }
}

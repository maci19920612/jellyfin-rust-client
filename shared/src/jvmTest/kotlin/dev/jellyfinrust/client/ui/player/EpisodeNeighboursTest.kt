package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.testing.episode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpisodeNeighboursTest {
    private val s1e1 = episode("a", season = 1, number = 1)
    private val s1e2 = episode("b", season = 1, number = 2)
    private val s2e1 = episode("c", season = 2, number = 1)
    private val special = episode("sp", season = 0, number = 1)
    private val all = listOf(s2e1, special, s1e2, s1e1) // the server's order doesn't matter

    @Test
    fun theFirstEpisodeHasNoPreviousOne() {
        val n = episodeNeighbours(all, s1e1)
        assertNull(n.previous)
        assertEquals("b", n.next?.id)
        assertEquals("a", n.first?.id)
    }

    @Test
    fun nextCrossesTheSeasonBoundaryAndBack() {
        assertEquals("c", episodeNeighbours(all, s1e2).next?.id)
        assertEquals("b", episodeNeighbours(all, s2e1).previous?.id)
    }

    @Test
    fun theLastEpisodeHasNoNextOne() {
        assertNull(episodeNeighbours(all, s2e1).next)
    }

    @Test
    fun specialsAreSkippedUnlessTheCurrentOneIsASpecial() {
        assertEquals("c", episodeNeighbours(all, s1e2).next?.id) // not the special
        assertEquals("a", episodeNeighbours(all, s2e1).first?.id)
        assertNull(episodeNeighbours(all, special).previous)
        assertEquals("a", episodeNeighbours(all, special).next?.id) // a special sits before season 1
        assertEquals("a", episodeNeighbours(all, s1e1).first?.id)
    }

    @Test
    fun anEpisodeNotInTheListHasNoNeighbours() {
        val n = episodeNeighbours(listOf(s1e1, s1e2), s2e1)
        assertNull(n.previous)
        assertNull(n.next)
    }

    @Test
    fun theLabelNamesTheEpisodeCode() {
        assertEquals("S1:E2 · Episode b", episodeNeighbours(all, s1e1).next?.label)
    }
}

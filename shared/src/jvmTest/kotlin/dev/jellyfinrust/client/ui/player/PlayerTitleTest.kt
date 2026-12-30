package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerTitleTest {
    private val pilot = episode("e1", season = 1, number = 2, name = "Pilot")

    @Test
    fun aFilmShowsItsNameAlone() {
        assertEquals("Test Movie" to null, playerTitles(movie("m1", "Test Movie")))
    }

    @Test
    fun anEpisodeShowsItsNumbersAndNameUnderItsSeries() {
        assertEquals("Series s1" to "S1:E2 - Pilot", playerTitles(pilot))
        assertEquals("Series s1" to "S0:E2 - Pilot", playerTitles(pilot.copy(parentIndexNumber = 0))) // a special
    }

    @Test
    fun theShortTitleHasTheNumbersWithoutTheName() {
        assertEquals("Test Movie", shortTitle(movie("m1", "Test Movie")))
        assertEquals("Series s1 S1:E2", shortTitle(pilot))
        assertEquals("Series s1 Now - or never", shortTitle(pilot.copy(name = "Now - or never", parentIndexNumber = null, indexNumber = null)))
        assertEquals("S1:E2 - Pilot", shortTitle(pilot.copy(seriesName = null)))
    }

    @Test
    fun missingNumbersLeaveNoSeparators() {
        assertEquals("Series s1" to "Pilot", playerTitles(pilot.copy(parentIndexNumber = null, indexNumber = null)))
        assertEquals("Series s1" to "S1 - Pilot", playerTitles(pilot.copy(indexNumber = null)))
        assertEquals("Series s1" to "E2 - Pilot", playerTitles(pilot.copy(parentIndexNumber = null)))
    }

    @Test
    fun aMissingNameLeavesNoSeparator() {
        assertEquals("Series s1" to "S1:E2", playerTitles(pilot.copy(name = "")))
        assertEquals("Series s1" to null, playerTitles(pilot.copy(name = "", parentIndexNumber = null, indexNumber = null)))
    }

    @Test
    fun anEpisodeWithoutASeriesNameShowsItsNumbersAndNameOnTheFirstLine() {
        assertEquals("S1:E2 - Pilot" to null, playerTitles(pilot.copy(seriesName = null)))
        assertEquals("S1:E2 - Pilot" to null, playerTitles(pilot.copy(seriesName = "")))
        assertEquals("Pilot" to null, playerTitles(pilot.copy(seriesName = null, parentIndexNumber = null, indexNumber = null)))
    }
}

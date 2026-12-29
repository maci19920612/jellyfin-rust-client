package dev.jellyfinrust.client.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SwipeLevelsTest {
    private var screen = 0.5f
    private val brightness = BorrowedBrightness(read = { screen }, write = { screen = it })

    @Test
    fun theSystemsBrightnessComesBackAfterAnyNumberOfChanges() {
        brightness.set(0.8f)
        brightness.set(0.2f)
        assertEquals(0.2f, screen)
        brightness.reset()
        assertEquals(0.5f, screen)
    }

    @Test
    fun aResetWithoutAChangeLeavesTheScreenAlone() {
        screen = 0.7f // changed by the user, not by the player
        brightness.reset()
        assertEquals(0.7f, screen)
        brightness.set(0.1f)
        brightness.reset()
        screen = 0.6f
        brightness.reset()
        assertEquals(0.6f, screen, "given back once")
    }

    @Test
    fun awayTheSystemsBrightnessIsBackAndTheChosenOneReturnsWithTheApp() {
        brightness.set(0.9f)
        brightness.leave()
        assertEquals(0.5f, screen)
        brightness.comeBack()
        assertEquals(0.9f, screen)
        brightness.reset()
        assertEquals(0.5f, screen)
    }

    @Test
    fun aBrightnessTheUserSetsMeanwhileStays() {
        brightness.set(0.9f)
        brightness.leave()
        screen = 0.3f // in Control Centre
        brightness.comeBack()
        assertEquals(0.3f, screen)
        brightness.reset()
        assertEquals(0.3f, screen)
        // And it is the one given back after the next change.
        brightness.set(1f)
        brightness.reset()
        assertEquals(0.3f, screen)
    }

    @Test
    fun aPlayerClosedWhileAwayLeavesNothingBehind() {
        brightness.set(0.9f)
        brightness.leave()
        screen = 0.4f
        brightness.reset() // the sleep timer
        assertEquals(0.4f, screen)
        brightness.comeBack()
        assertEquals(0.4f, screen)
    }

    @Test
    fun aChangeWhileAwayIsNotMade() {
        brightness.leave()
        assertEquals(0.5f, brightness.set(0.9f))
        assertEquals(0.5f, screen)
        brightness.comeBack()
        assertEquals(0.5f, screen)
    }

    @Test
    fun levelsAndAndroidsBrightnessesConvertBothWays() {
        for (percent in 0..100) {
            val level = percent / 100f
            assertEquals(level, levelOfBrightness(brightnessOfLevel(level)), 0.002f)
        }
        val steps = (0..100).map { brightnessOfLevel(it / 100f) }
        assertTrue(steps.zipWithNext().all { (a, b) -> a < b }, "brighter at every step")
        assertEquals(1f, steps.last(), 0.001f)
        assertTrue(steps.first() > 0, "never off")
        // As Android's slider has it: half way up is a twelfth of the light.
        assertEquals(1 / 12f, steps[50], 0.005f)
    }

    @Test
    fun whatIsOutOfRangeIsTakenForTheNearestLevel() {
        assertEquals(0f, levelOfBrightness(0f))
        assertEquals(1f, levelOfBrightness(8f), 0.001f) // some devices count their setting further than 255
        assertEquals(brightnessOfLevel(1f), brightnessOfLevel(1.5f))
        assertEquals(brightnessOfLevel(0f), brightnessOfLevel(-1f))
    }
}

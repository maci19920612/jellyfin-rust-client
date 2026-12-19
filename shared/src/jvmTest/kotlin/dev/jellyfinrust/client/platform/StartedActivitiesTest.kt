package dev.jellyfinrust.client.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartedActivitiesTest {
    @Test
    fun theAppIsOnScreenFromItsFirstStartedActivityToItsLastStoppedOne() {
        val a = StartedActivities()
        assertFalse(a.any)
        assertTrue(a.start())
        assertTrue(a.any)
        assertFalse(a.start()) // a second activity over the first
        assertFalse(a.stop(toBeRemade = false))
        assertTrue(a.any)
        assertTrue(a.stop(toBeRemade = false))
        assertFalse(a.any)
        assertTrue(a.start()) // and back
    }

    @Test
    fun anActivityMadeAgainForAConfigurationChangeNeverLeavesTheScreen() {
        val a = StartedActivities()
        a.start()
        assertFalse(a.stop(toBeRemade = true)) // would drop the player's video track and buffer it again
        assertTrue(a.any)
        assertFalse(a.start()) // its successor
        assertTrue(a.any)
        // The count is as before: leaving the app is still seen, once.
        assertTrue(a.stop(toBeRemade = false))
        assertFalse(a.any)
        assertTrue(a.start())
    }

    @Test
    fun anActivityMadeAgainWhileTheAppIsAwayIsCountedAsAnyOther() {
        val a = StartedActivities()
        a.start()
        a.stop(toBeRemade = false) // the app was left
        // Android makes the stopped activity again without stopping it once more: its successor starts and stops.
        assertTrue(a.start())
        assertTrue(a.stop(toBeRemade = false))
        assertFalse(a.any)
    }
}

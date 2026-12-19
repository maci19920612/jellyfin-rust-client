package dev.jellyfinrust.client.platform

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IosAppStateTest {
    private fun post(name: String?) = NSNotificationCenter.defaultCenter.postNotificationName(name, null)

    @AfterTest
    fun backOnScreen() = post(UIApplicationWillEnterForegroundNotification)

    @Test
    fun aListenerHearsOfEveryChangeBeforeTheNotificationReturnsUntilItStops() {
        val heard = mutableListOf<Boolean>()
        val watch = IosAppState.observe { heard += it }
        assertTrue(watch.inForeground)
        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(listOf(false), heard) // told inside the notification: the GPU may not be used after it
        assertFalse(IosAppState.inForeground)
        post(UIApplicationWillEnterForegroundNotification)
        assertEquals(listOf(false, true), heard)
        watch.stop()
        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(listOf(false, true), heard)
    }

    @Test
    fun aListenerIsToldAfterTheStateHasChanged() {
        // Whoever is told may ask for the state: it is never the one from before the notification.
        val seen = mutableListOf<Boolean>()
        val watch = IosAppState.observe { seen += IosAppState.inForeground }
        post(UIApplicationDidEnterBackgroundNotification)
        post(UIApplicationWillEnterForegroundNotification)
        watch.stop()
        assertEquals(listOf(false, true), seen)
    }

    @Test
    fun aListenerThatBeginsInTheBackgroundIsAnsweredSoAndToldOnlyOfWhatFollows() {
        post(UIApplicationDidEnterBackgroundNotification)
        val heard = mutableListOf<Boolean>()
        val watch = IosAppState.observe { heard += it }
        assertFalse(watch.inForeground)
        assertTrue(heard.isEmpty())
        post(UIApplicationWillEnterForegroundNotification)
        assertEquals(listOf(true), heard)
        watch.stop()
    }
}

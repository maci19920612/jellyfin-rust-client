package dev.jellyfinrust.client.platform

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class IosSwipeLevelsTest {
    private fun post(name: String?) = NSNotificationCenter.defaultCenter.postNotificationName(name, null)

    @AfterTest
    fun active() = post(UIApplicationDidBecomeActiveNotification)

    @Test
    fun theSystemsBrightnessIsBackWhileTheAppIsNotActive() {
        var screen = 0.5f
        val brightness = iosScreenBrightness(read = { screen }, write = { screen = it })
        brightness.set(0.9f)
        post(UIApplicationWillResignActiveNotification)
        assertEquals(0.5f, screen)
        post(UIApplicationDidBecomeActiveNotification)
        assertEquals(0.9f, screen)
        brightness.reset()
        assertEquals(0.5f, screen)
    }
}

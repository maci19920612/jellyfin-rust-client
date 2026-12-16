package dev.jellyfinrust.client.platform

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.posix.usleep
import kotlin.concurrent.Volatile

/**
 * Whether the app is on screen, readable on any thread (UIKit's own answer is for the main thread
 * only). It listens from its first use, which the app makes at its start, on screen.
 */
internal object IosAppState {
    @Volatile
    var inForeground = true
        private set

    init {
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, null) { inForeground = false }
        center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { inForeground = true }
    }

    /** Blocks the calling thread, never the main one, until the app is on screen. */
    fun awaitForeground() {
        while (!inForeground) usleep(100_000u)
    }
}

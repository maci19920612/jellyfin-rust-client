package dev.jellyfinrust.client.platform

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIScreen

/**
 * The phone's brightness, given back to the system while the app is not active. iOS keeps what an
 * app sets after the app is left, and may ignore a change made in the background: so this listens
 * to the app becoming inactive, which comes before that (also when Control Centre is pulled over
 * it, to show and change the system's level), and not to [IosAppState].
 */
internal fun iosScreenBrightness(
    read: () -> Float = { UIScreen.mainScreen.brightness.toFloat() },
    write: (Float) -> Unit = { UIScreen.mainScreen.brightness = it.toDouble() },
): ScreenBrightness {
    val brightness = BorrowedBrightness(read, write)
    val center = NSNotificationCenter.defaultCenter
    // For as long as the app runs: there is one, made with the platform services.
    center.addObserverForName(UIApplicationWillResignActiveNotification, null, null) { brightness.leave() }
    center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, null) { brightness.comeBack() }
    return brightness
}

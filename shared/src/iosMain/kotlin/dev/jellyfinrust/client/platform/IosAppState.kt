package dev.jellyfinrust.client.platform

import platform.Foundation.NSLock
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.posix.usleep
import kotlin.concurrent.Volatile

/**
 * Whether the app is on screen, readable on any thread (UIKit's own answer is for the main thread
 * only). It listens from its first use, which the app makes at its start: on screen, or else
 * [startedInBackground] says so.
 *
 * It is the one listener to iOS for this, and tells the others ([observe]): two listeners to the
 * same notification are called in no promised order, so one that asked the other for the state
 * might be given the state from before the notification.
 */
internal object IosAppState {
    @Volatile
    var inForeground = true
        private set

    /** Held while the state changes and the listeners hear of it: a listener is added or removed between two changes, not during one. */
    private val lock = NSLock()
    private val listeners = mutableListOf<(Boolean) -> Unit>()

    init {
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, null) { changed(foreground = false) }
        center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { changed(foreground = true) }
        // An app that iOS started in the background comes on screen for the first time later: active, it is there for sure.
        center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, null) { if (!inForeground) changed(foreground = true) }
    }

    /** iOS started the app for its downloads, not on screen. On the main thread, like iOS's notifications. */
    fun startedInBackground() = changed(foreground = false)

    private fun changed(foreground: Boolean) = locked {
        inForeground = foreground
        for (listener in listeners.toList()) listener(foreground)
    }

    /** What [observe] answers: the state when the listening began, and how to end it. */
    class Watch(val inForeground: Boolean, val stop: () -> Unit)

    /**
     * Calls [listener] with whether the app is on screen at every notification of iOS from now on
     * (also one that repeats the last), on the main thread and before that notification returns:
     * what may not go on in the background can be stopped in it. Every change is either in the
     * answer's state or told to [listener], never both or neither. After [Watch.stop] returns,
     * [listener] is not called any more. Neither may be called from [listener].
     */
    fun observe(listener: (inForeground: Boolean) -> Unit): Watch = locked {
        listeners += listener
        Watch(inForeground) { locked { listeners -= listener } }
    }

    private inline fun <R> locked(block: () -> R): R {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /** Blocks the calling thread, never the main one, until the app is on screen. */
    fun awaitForeground() {
        while (!inForeground) usleep(100_000u)
    }
}

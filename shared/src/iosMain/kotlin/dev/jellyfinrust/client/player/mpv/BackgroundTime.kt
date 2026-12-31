package dev.jellyfinrust.client.player.mpv

import platform.Foundation.NSLock
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid

/**
 * Time to go on in the background while nothing sounds. iOS keeps an app with the `audio`
 * background mode running for as long as it plays, and suspends it soon after: between two
 * episodes (the end of one, asking the server for the next, loading it) it would stop for good.
 * [begin] asks for the time as the sound stops, [end] gives it back once it sounds again.
 * Both may be called from any thread, and more than once.
 */
interface BackgroundTime {
    fun begin()
    fun end()
}

/** For tests, which have no app. */
object NoBackgroundTime : BackgroundTime {
    override fun begin() = Unit
    override fun end() = Unit
}

/** A UIKit background task: about half a minute at most, after which iOS takes the time back ([end] by its expiration handler). */
class UiBackgroundTime(private val what: String = "Playback between two files") : BackgroundTime {
    private val lock = NSLock()
    private var task: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid

    override fun begin() {
        lock.lock()
        try {
            if (task != UIBackgroundTaskInvalid) return
            task = UIApplication.sharedApplication.beginBackgroundTaskWithName(what) { end() }
        } finally {
            lock.unlock()
        }
    }

    override fun end() {
        lock.lock()
        val ended = task
        task = UIBackgroundTaskInvalid
        lock.unlock()
        if (ended != UIBackgroundTaskInvalid) UIApplication.sharedApplication.endBackgroundTask(ended)
    }
}

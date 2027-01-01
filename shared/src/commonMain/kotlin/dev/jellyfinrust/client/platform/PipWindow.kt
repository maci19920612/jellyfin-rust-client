package dev.jellyfinrust.client.platform

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One activity's picture in picture window: tells [host] whether it is open, and when the user closed it. Everything happens
 * on the main thread, where [scope] runs too.
 */
class PipWindow(private val host: MutablePlaybackHost, private val scope: CoroutineScope) {
    private var closing: Job? = null

    /** The activity is started, in the window or not ([inPip]). */
    fun onStarted(inPip: Boolean) {
        closing?.cancel()
        closing = null
        host.onPipModeChanged(inPip)
    }

    /**
     * Android says that the window opened or is gone. Gone with the activity not [started], it was closed; or it is opened
     * again while the screen was off, from the lock screen, and the activity starts a moment later. Playback is paused and
     * its position reported since the activity stopped, so there is time to see which.
     */
    fun onModeChanged(inPip: Boolean, started: Boolean) {
        closing?.cancel()
        closing = null
        host.onPipModeChanged(inPip)
        if (inPip || started) return
        closing = scope.launch {
            delay(OPENS_WITHIN_MS)
            closing = null
            host.onPipClosed()
        }
    }

    /**
     * The activity goes, and the window with it: Android doesn't say so for one that finishes in the window. One that is
     * [remade] has its window again after that.
     */
    fun onDisposed(remade: Boolean) {
        val closed = closing != null
        closing?.cancel()
        closing = null
        host.onPipModeChanged(false)
        if (closed && !remade) host.onPipClosed()
    }

    private companion object {
        const val OPENS_WITHIN_MS = 1_000L
    }
}

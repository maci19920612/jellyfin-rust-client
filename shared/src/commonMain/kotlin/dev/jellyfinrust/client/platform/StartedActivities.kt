package dev.jellyfinrust.client.platform

/**
 * Counts an Android app's started activities, which says whether the app is on screen. An activity
 * that Android makes again for a change of configuration (one the manifest doesn't take itself) is
 * stopped and its successor started in one go: the app never left the screen, and is not said to.
 */
class StartedActivities {
    private var started = 0

    /** Activities stopped to be made again, whose successors haven't started yet. */
    private var remaking = 0

    val any: Boolean get() = started > 0

    /** An activity started. True when the app came on screen with it. */
    fun start(): Boolean {
        if (remaking > 0) {
            remaking-- // it takes the place of the one that was stopped, which is still counted
            return false
        }
        return started++ == 0
    }

    /** An activity stopped, [toBeRemade] for a change of configuration. True when the app left the screen with it. */
    fun stop(toBeRemade: Boolean): Boolean {
        if (toBeRemade) {
            remaking++
            return false
        }
        return --started == 0
    }
}

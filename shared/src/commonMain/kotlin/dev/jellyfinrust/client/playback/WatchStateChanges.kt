package dev.jellyfinrust.client.playback

/**
 * The items whose watch state playback may have changed: each played item and, for an episode, its
 * series, noted when it starts and again when it ends. A screen coming back refreshes just those, and nothing when nothing was played. Each
 * screen keeps its own [mark] and asks what changed since. Use it from the main thread.
 */
class WatchStateChanges {
    private var version = 0L
    private val changedAt = HashMap<String, Long>()

    fun record(ids: Collection<String>) {
        version++
        ids.forEach { changedAt[it] = version }
    }

    /** Where things stand now, for [changedSince] later. */
    fun mark(): Long = version

    fun changedSince(mark: Long): Set<String> = changedAt.filterValues { it > mark }.keys.toSet()
}

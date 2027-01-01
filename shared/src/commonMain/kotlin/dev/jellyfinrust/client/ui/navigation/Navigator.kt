package dev.jellyfinrust.client.ui.navigation

import androidx.compose.runtime.mutableStateListOf
import dev.jellyfinrust.client.playback.RemotePlayback
import dev.jellyfinrust.client.playback.SegmentKind

/** Where the app can go. */
sealed interface Route {
    data object Login : Route
    data object Home : Route
    data class Library(val id: String, val name: String, val collectionType: String?) : Route
    data class Movie(val itemId: String) : Route
    /** [seasonId] picks the season tab to open on; null opens the first. */
    data class Series(val itemId: String, val seasonId: String? = null) : Route
    data object Downloads : Route
    data object Settings : Route
    /** The screen of one setting, or of a group of them, opened from [Settings]. */
    sealed interface SettingDetails : Route
    data object AfterEpisodeSetting : SettingDetails
    /** What to skip: a row for each kind of segment, which opens its [SkipSetting]. */
    data object SkipSettings : SettingDetails
    data class SkipSetting(val kind: SegmentKind) : SettingDetails
    /** The settings that are still being tried out, a switch each. */
    data object ExperimentalSettings : SettingDetails
    /** [restart] starts from 0:00 instead of the resume point; [from] continues the playback of another device, which stops. */
    data class Player(val itemId: String, val restart: Boolean = false, val from: RemotePlayback? = null) : Route
}

/**
 * A back stack of routes. Each entry keeps its screen model, so going back restores the screen as
 * it was (scroll position, loaded data) without reloading it.
 */
class Navigator(start: Route) {
    class Entry internal constructor(val route: Route, val key: Long)

    private var nextKey = 0L
    private val stack = mutableStateListOf(Entry(start, nextKey++))
    private val models = mutableMapOf<Long, ScreenModel>()

    val entries: List<Entry> get() = stack
    val current: Entry get() = stack.last()

    /** Whether there is a screen to go back to (the in-app back button). */
    val canGoBack: Boolean get() = stack.size > 1

    /**
     * Whether the system Back (Android) stays in the app: anywhere above the root, and on a
     * top-level screen other than Home, where Back returns Home as Android apps do.
     */
    val handlesSystemBack: Boolean get() = canGoBack || current.route !in setOf(Route.Home, Route.Login)

    /** Pops, or from a top-level screen goes Home. Returns false when Back should leave the app. */
    fun systemBack(): Boolean = when {
        canGoBack -> pop()
        handlesSystemBack -> {
            resetTo(Route.Home)
            true
        }
        else -> false
    }

    fun push(route: Route) {
        stack.add(Entry(route, nextKey++))
    }

    /** Goes back one screen; false when already at the root. */
    fun pop(): Boolean {
        if (stack.size <= 1) return false
        dispose(stack.removeAt(stack.lastIndex))
        return true
    }

    fun resetTo(route: Route) {
        stack.toList().forEach(::dispose)
        stack.clear()
        stack.add(Entry(route, nextKey++))
    }

    /** Disposes every screen model; call when the UI goes away for good. */
    fun disposeAll() {
        models.values.toList().forEach { it.dispose() }
        models.clear()
    }

    /** Tells every open screen, also those under the current one, that the server can be reached again. */
    fun onServerBack() {
        models.values.toList().forEach { it.onServerBack() }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : ScreenModel> model(entry: Entry, create: () -> T): T =
        models.getOrPut(entry.key, create) as T

    private fun dispose(entry: Entry) {
        models.remove(entry.key)?.dispose()
    }
}

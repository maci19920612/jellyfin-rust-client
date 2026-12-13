package dev.jellyfinrust.client.ui.navigation

import androidx.compose.runtime.mutableStateListOf

/** Where the app can go. */
sealed interface Route {
    data object Login : Route
    data object Home : Route
    data class Library(val id: String, val name: String, val collectionType: String?) : Route
    data class Movie(val itemId: String) : Route
    /** [seasonId] picks the season tab to open on; null opens the first. */
    data class Series(val itemId: String, val seasonId: String? = null) : Route
    data object Downloads : Route
    data class Player(val itemId: String) : Route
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

    /** Whether there is a screen to go back to (the back button and the system Back gesture). */
    val canGoBack: Boolean get() = stack.size > 1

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

    @Suppress("UNCHECKED_CAST")
    fun <T : ScreenModel> model(entry: Entry, create: () -> T): T =
        models.getOrPut(entry.key, create) as T

    private fun dispose(entry: Entry) {
        models.remove(entry.key)?.dispose()
    }
}

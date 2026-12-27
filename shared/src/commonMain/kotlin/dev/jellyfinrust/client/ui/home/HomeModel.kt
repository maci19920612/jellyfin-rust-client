package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.HomeSource
import dev.jellyfinrust.client.data.SavedLibrary
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.SavedFirst
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlin.coroutines.CoroutineContext

class HomeModel(
    source: HomeSource,
    context: CoroutineContext = Dispatchers.Main,
    /** Runs before a refresh; waits for a playback stop report still on its way to the server. */
    beforeRefresh: suspend () -> Unit = {},
    /** Shown until [source] answers, and for as long as it fails. */
    saved: SavedLibrary = SavedLibrary.None,
    /** Asks the server whether it is there; see [refresh]. */
    checkServer: suspend () -> Boolean = { true },
    /** Called on every reload after the first, so a retry here also retries the sidebar. */
    private val onReload: () -> Unit = {},
) : ScreenModel(context) {
    private val home = SavedFirst(scope, saved::home, source::home, beforeRefresh, checkServer, "Couldn't load the home screen")
    val state: StateFlow<Loadable<HomeData>> = home.state
    /** Whether a [refresh] is running. */
    val refreshing: StateFlow<Boolean> = home.refreshing

    init {
        home.load()
    }

    fun reload() {
        onReload()
        home.retry()
    }

    /** Swiped down: checks the server first, also when it is known to be offline, then loads everything again. */
    fun refresh() = home.refresh(reached = onReload)

    /** The sidebar listens for the server itself, so only the rows are loaded here. */
    override fun retryFailed() {
        home.load()
    }
    override val loadStatus get() = home.status

    private var shown = false

    /**
     * The screen is showing (again). Coming back, for example from the player, reloads after
     * playback's reports, so "Continue watching" shows the new positions. Loaded rows stay on screen
     * meanwhile and if that fails; a [reload] replaces this refresh.
     */
    fun onShown() {
        if (shown) home.loadAfterPlayback()
        shown = true
    }
}

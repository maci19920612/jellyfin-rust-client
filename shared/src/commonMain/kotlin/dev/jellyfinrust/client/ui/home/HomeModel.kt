package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.HomeSource
import dev.jellyfinrust.client.data.SavedLibrary
import dev.jellyfinrust.client.playback.RemotePlayback
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.SavedFirst
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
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
    /** What the user's other devices play now. */
    private val playingElsewhere: suspend () -> List<RemotePlayback> = { emptyList() },
    /** Whether the server can't be reached: it isn't asked what plays elsewhere then, and nothing is offered. */
    private val offline: Flow<Boolean> = flowOf(false),
    /** Called on every reload after the first, so a retry here also retries the sidebar. */
    private val onReload: () -> Unit = {},
) : ScreenModel(context) {
    private val home = SavedFirst(scope, saved::home, source::home, beforeRefresh, checkServer, "Couldn't load the home screen")
    val state: StateFlow<Loadable<HomeData>> = home.state
    /** Whether a [refresh] is running. */
    val refreshing: StateFlow<Boolean> = home.refreshing

    private val offers = MutableStateFlow<List<RemotePlayback>>(emptyList())

    /** What plays on the user's other devices, to be continued here; known while [watchElsewhere] runs. */
    val elsewhere: StateFlow<List<RemotePlayback>> = offers.asStateFlow()

    /** Counts the user's refreshes: each asks at once what plays elsewhere. */
    private val refreshes = MutableStateFlow(0)

    /**
     * Keeps [elsewhere] up to date until it is cancelled: run it only while the screen can be seen, since it asks the server
     * every [ELSEWHERE_MS]. Not while [offline]; it asks at once when the server is back, and when the user refreshes.
     */
    suspend fun watchElsewhere() {
        try {
            combine(offline, refreshes) { off, _ -> off }.collectLatest { off ->
                if (off) offers.value = emptyList()
                while (!off) {
                    offers.value = try {
                        playingElsewhere()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList() // the server is away, and nothing could be continued
                    }
                    delay(ELSEWHERE_MS)
                }
            }
        } finally {
            offers.value = emptyList() // out of date when the screen comes back
        }
    }

    init {
        home.load()
    }

    fun reload() {
        onReload()
        home.retry()
    }

    /** Swiped down: checks the server first, also when it is known to be offline, then loads everything again. */
    fun refresh() = home.refresh(reached = {
        onReload()
        refreshes.value++
    })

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

    private companion object {
        const val ELSEWHERE_MS = 10_000L
    }
}

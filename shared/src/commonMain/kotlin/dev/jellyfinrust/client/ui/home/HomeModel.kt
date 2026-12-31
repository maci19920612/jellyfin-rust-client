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
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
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
    /** The same as the server tells it by itself: at once, and after every change. Null while it can't; without this flow it is only asked. */
    private val elsewhereChanges: Flow<List<RemotePlayback>?>? = null,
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

    /**
     * What plays on the user's other devices, to be continued here; known while [watchElsewhere] runs. It changes only with
     * what the screen shows of it, not with every report of a position: [latest] has that.
     */
    val elsewhere: StateFlow<List<RemotePlayback>> = offers.asStateFlow()

    private var newest = emptyList<RemotePlayback>()

    /** [offer] as it was last heard of. */
    fun latest(offer: RemotePlayback): RemotePlayback = newest.firstOrNull { it.sessionId == offer.sessionId } ?: offer

    private fun offer(now: List<RemotePlayback>) {
        newest = now
        // The server lists the one that reported last first: those on screen keep their places, and a new one comes above them.
        val places = offers.value.map { it.sessionId }
        val ordered = now.sortedBy { places.indexOf(it.sessionId) }
        if (ordered.map(::asShown) != offers.value.map(::asShown)) offers.value = ordered
    }

    private fun asShown(p: RemotePlayback) =
        p.copy(positionMs = 0, audioStreamIndex = null, subtitleStreamIndex = null, mediaSourceId = null, reportedAt = null)

    /** The server told of changes by itself when it was last given the time to: it is waited for before it is asked. */
    private var isTold = elsewhereChanges != null

    /** Counts the user's refreshes: each asks at once what plays elsewhere. */
    private val refreshes = MutableStateFlow(0)

    /**
     * Keeps [elsewhere] up to date until it is cancelled: run it only while the screen can be seen, since it holds a
     * connection to the server, or asks it every [ELSEWHERE_MS]. Not while [offline]; it starts afresh when the server is back.
     */
    suspend fun watchElsewhere() {
        try {
            offline.collectLatest { off -> if (off) offer(emptyList()) else followElsewhere() }
        } finally {
            offer(emptyList()) // out of date when the screen comes back
        }
    }

    /**
     * Takes what [elsewhereChanges] tells. The server is asked instead, every [ELSEWHERE_MS], from when it has told nothing for
     * [TOLD_WAIT_MS] after the start or a lost connection (an older server, or one that refuses) until it does; and once at a refresh.
     */
    private suspend fun followElsewhere() = coroutineScope {
        var polling: Job? = null
        var asking: Job? = null
        suspend fun ask() {
            val now = try {
                playingElsewhere()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (polling == null) return // what the server told last still counts
                emptyList() // the server is away, and nothing could be continued
            }
            offer(now)
        }
        fun poll(afterMs: Long) {
            polling?.cancel()
            polling = launch {
                delay(afterMs)
                isTold = false
                while (true) {
                    ask()
                    delay(ELSEWHERE_MS)
                }
            }
        }
        poll(afterMs = if (isTold) TOLD_WAIT_MS else 0)
        launch {
            refreshes.drop(1).collect {
                if (polling != null) return@collect poll(afterMs = 0)
                asking?.cancel()
                asking = launch { ask() }
            }
        }
        elsewhereChanges?.collect { now ->
            if (now == null) {
                if (polling == null) poll(afterMs = TOLD_WAIT_MS)
            } else {
                polling?.cancel()
                polling = null
                asking?.cancel() // its answer may be older
                isTold = true
                offer(now)
            }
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
        const val TOLD_WAIT_MS = 3_000L
    }
}

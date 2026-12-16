package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.HomeSource
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.status
import dev.jellyfinrust.client.ui.navigation.LoadStatus
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

class HomeModel(
    private val source: HomeSource,
    context: CoroutineContext = Dispatchers.Main,
    /** Runs before a refresh; waits for a playback stop report still on its way to the server. */
    private val beforeRefresh: suspend () -> Unit = {},
    /** Called on every reload after the first, so a retry here also retries the sidebar. */
    private val onReload: () -> Unit = {},
) : ScreenModel(context) {
    private val current = MutableStateFlow<Loadable<HomeData>>(Loadable.Loading)
    val state: StateFlow<Loadable<HomeData>> = current.asStateFlow()
    private var loading: Job? = null

    init {
        load()
    }

    fun reload() {
        onReload()
        load()
    }

    /** The sidebar listens for the server itself, so only the rows are loaded here. */
    override fun retryFailed() = load()
    override val loadStatus get() = current.map { it.status() }

    private fun load() {
        loading?.cancel()
        current.value = Loadable.Loading
        loading = scope.launch {
            current.value = try {
                Loadable.Ready(source.home())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Loadable.Failed(e.message ?: "Couldn't load the home screen")
            }
        }
    }

    private var shown = false

    /**
     * The screen is showing (again). Coming back, for example from the player, reloads after
     * [beforeRefresh], so "Continue watching" shows the new positions. Loaded rows stay on screen
     * meanwhile and if that fails; a [reload] replaces this refresh.
     */
    fun onShown() {
        if (!shown) {
            shown = true
            return
        }
        val quiet = current.value is Loadable.Ready
        loading?.cancel()
        if (!quiet) current.value = Loadable.Loading
        loading = scope.launch {
            try {
                beforeRefresh()
                current.value = Loadable.Ready(source.home())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!quiet) current.value = Loadable.Failed(e.message ?: "Couldn't load the home screen")
            }
        }
    }
}

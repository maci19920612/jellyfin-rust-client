package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.HomeSource
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import dev.jellyfinrust.client.ui.navigation.routeFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

class HomeModel(
    private val source: HomeSource,
    context: CoroutineContext = Dispatchers.Main,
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

    private fun load() {
        loading?.cancel()
        current.value = Loadable.Loading
        loading = scope.launch {
            current.value = try {
                Loadable.Ready(source.home().openableOnly())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Loadable.Failed(e.message ?: "Couldn't load the home screen")
            }
        }
    }
}

/** Leaves out what the app can't open (collections, folders), and rows left empty by that. */
private fun HomeData.openableOnly() = HomeData(
    resume = resume.filter { routeFor(it) != null },
    latest = latest.map { row -> row.copy(items = row.items.filter { routeFor(it) != null }) }.filter { it.items.isNotEmpty() },
)

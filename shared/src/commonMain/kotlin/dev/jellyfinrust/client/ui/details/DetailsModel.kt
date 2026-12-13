package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.SeriesSource
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

private fun failure(e: Exception) = Loadable.Failed(e.message ?: "Couldn't load this")

class MovieDetailsModel(
    private val source: ItemSource,
    private val itemId: String,
    context: CoroutineContext = Dispatchers.Main,
) : ScreenModel(context) {
    private val current = MutableStateFlow<Loadable<BaseItemDto>>(Loadable.Loading)
    val state: StateFlow<Loadable<BaseItemDto>> = current.asStateFlow()
    private var loadJob: Job? = null

    init {
        reload()
    }

    fun reload() {
        loadJob?.cancel()
        current.value = Loadable.Loading
        loadJob = scope.launch {
            current.value = try {
                Loadable.Ready(source.item(itemId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
            }
        }
    }
}

data class SeriesData(
    val series: BaseItemDto,
    val seasons: List<BaseItemDto>,
    val selectedSeasonId: String?,
    val episodes: Loadable<List<BaseItemDto>>,
)

class SeriesDetailsModel(
    private val source: SeriesSource,
    private val seriesId: String,
    context: CoroutineContext = Dispatchers.Main,
    initialSeasonId: String? = null,
) : ScreenModel(context) {
    /** The season to show after a (re)load: the one opened, then the one last picked. */
    private var preferredSeasonId = initialSeasonId
    private val current = MutableStateFlow<Loadable<SeriesData>>(Loadable.Loading)
    val state: StateFlow<Loadable<SeriesData>> = current.asStateFlow()
    private var episodesJob: Job? = null
    private var loadJob: Job? = null

    init {
        reload()
    }

    fun reload() {
        loadJob?.cancel()
        episodesJob?.cancel()
        current.value = Loadable.Loading
        loadJob = scope.launch {
            try {
                val series = source.item(seriesId)
                val seasons = source.seasons(seriesId)
                val pick = seasons.firstOrNull { it.id == preferredSeasonId }?.id ?: seasons.firstOrNull()?.id
                current.value = Loadable.Ready(SeriesData(series, seasons, pick, Loadable.Loading))
                if (pick != null) selectSeason(pick) else loadEpisodes(seasonId = null) // episodes straight in the series
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.value = failure(e)
            }
        }
    }

    fun selectSeason(seasonId: String) {
        val ready = current.value as? Loadable.Ready ?: return
        preferredSeasonId = seasonId
        current.value = Loadable.Ready(ready.value.copy(selectedSeasonId = seasonId, episodes = Loadable.Loading))
        loadEpisodes(seasonId)
    }

    /** Retries the episode list of what is shown: the selected season, or the whole series. */
    fun retryEpisodes() {
        val ready = current.value as? Loadable.Ready ?: return
        ready.value.selectedSeasonId?.let(::selectSeason) ?: run {
            current.value = Loadable.Ready(ready.value.copy(episodes = Loadable.Loading))
            loadEpisodes(seasonId = null)
        }
    }

    private fun loadEpisodes(seasonId: String?) {
        episodesJob?.cancel()
        episodesJob = scope.launch {
            setEpisodes(
                try {
                    Loadable.Ready(source.episodes(seriesId, seasonId))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure(e)
                },
            )
        }
    }

    private fun setEpisodes(episodes: Loadable<List<BaseItemDto>>) {
        current.update { state -> if (state is Loadable.Ready) Loadable.Ready(state.value.copy(episodes = episodes)) else state }
    }
}

package dev.jellyfinrust.client.ui.downloads

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.ui.components.DownloadButton
import dev.jellyfinrust.client.ui.components.GroupDownloadButton
import dev.jellyfinrust.client.ui.details.SeriesData
import kotlinx.coroutines.CancellationException

/** Item ids to mark as downloaded on posters: finished movies and episodes, and shows with a finished episode. */
fun downloadedIds(rows: List<DownloadEntity>): Set<String> = buildSet {
    for (row in rows) {
        if (row.state != DownloadState.Done) continue
        add(row.itemId)
        row.seriesId?.let(::add)
    }
}

/** The download button of a movie or an episode. */
@Composable
fun ItemDownloadSlot(item: BaseItemDto, downloads: Map<String, DownloadEntity>, actions: DownloadActions, compact: Boolean = false) {
    DownloadButton(
        item.id, downloads[item.id],
        onDownload = { actions.download(item.id) },
        onPause = { actions.pause(item.id) },
        onResume = { actions.resume(item.id) },
        onDelete = { actions.delete(item.id) },
        compact = compact,
    )
}

/**
 * "Download season" for the selected season, counted against the server's count of its episodes
 * with a file: the loaded list can hold missing episodes, which are never queued.
 */
@Composable
fun SeasonDownloadSlot(
    data: SeriesData,
    rows: List<DownloadEntity>,
    actions: DownloadActions,
    episodeCount: suspend (seriesId: String, seasonId: String) -> Int,
) {
    val seasonId = data.selectedSeasonId ?: return
    val entities = rows.filter { it.seasonId == seasonId }
    val total = rememberEpisodeTotal(seasonId, entities) { episodeCount(data.series.id, seasonId) }
    GroupDownloadButton(
        "Download season", entities, total,
        onDownloadAll = { actions.downloadSeason(data.series.id, seasonId) },
        onDeleteAll = { actions.deleteAll(entities.map { it.itemId }) },
        tag = "download.season",
    )
}

/** "Download series", counted against the server's episode count once [episodeCount] answers. */
@Composable
fun SeriesDownloadSlot(data: SeriesData, rows: List<DownloadEntity>, actions: DownloadActions, episodeCount: suspend (String) -> Int) {
    val seriesId = data.series.id
    val entities = rows.filter { it.seriesId == seriesId }
    val total = rememberEpisodeTotal(seriesId, entities) { episodeCount(seriesId) }
    GroupDownloadButton(
        "Download series", entities, total,
        onDownloadAll = { actions.downloadSeries(seriesId) },
        onDeleteAll = { actions.deleteSeries(seriesId) },
        tag = "download.series",
    )
}

private const val COUNT_LOADING = -1
private const val COUNT_UNKNOWN = -2

/** The episode total for a group button: the server's [count] once it answers, never "complete" before. */
@Composable
private fun rememberEpisodeTotal(key: String, entities: List<DownloadEntity>, count: suspend () -> Int): Int {
    val answer by produceState(COUNT_LOADING, key) {
        value = try {
            count()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            COUNT_UNKNOWN
        }
    }
    return when (answer) {
        COUNT_LOADING -> 0
        COUNT_UNKNOWN -> entities.size // offline: count what has been requested
        else -> maxOf(answer, entities.size)
    }
}

/** Shows why a download action failed. */
@Composable
fun DownloadErrors(actions: DownloadActions, modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    LaunchedEffect(actions) { actions.errors.collect { host.showSnackbar(it) } }
    SnackbarHost(host, modifier)
}

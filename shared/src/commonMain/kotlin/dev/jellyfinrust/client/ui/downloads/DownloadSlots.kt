package dev.jellyfinrust.client.ui.downloads

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import dev.jellyfinrust.client.ui.components.LocalContentInsets
import dev.jellyfinrust.client.ui.components.withoutTop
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

/** Item ids that may have a saved download poster: finished movies and episodes, and their series and seasons. */
fun downloadPosterIds(rows: List<DownloadEntity>): Set<String> = buildSet {
    for (row in rows) {
        if (row.state != DownloadState.Done) continue
        add(row.itemId)
        row.seriesId?.let(::add)
        row.seasonId?.let(::add)
    }
}

/**
 * Whether [item] can be opened now. Online, everything can; offline, only what is downloaded
 * (see [downloadedIds]): a finished movie or episode, or a show with a finished episode.
 */
fun canOpen(item: BaseItemDto, offline: Boolean, downloaded: Set<String>): Boolean = !offline || item.id in downloaded

/** The download button of a movie or an episode. */
@Composable
fun ItemDownloadSlot(item: BaseItemDto, downloads: Map<String, DownloadEntity>, actions: DownloadActions, compact: Boolean = false) {
    DownloadButton(
        item.id, downloads[item.id],
        onDownload = { actions.download(item.id) },
        onPause = { actions.pause(item.id) },
        onResume = { actions.resume(item.id) },
        onCancel = { actions.cancel(item.id) },
        onDelete = { actions.delete(item.id) },
        compact = compact,
    )
}

/**
 * "Download season" for the selected season, counted against the episodes with a file the server
 * lists for it ([seasonEpisodes], the list "Download season" queues): not the loaded list, which can
 * hold missing episodes, and not the season id, since a season can list specials from another.
 */
@Composable
fun SeasonDownloadSlot(
    data: SeriesData,
    rows: List<DownloadEntity>,
    actions: DownloadActions,
    seasonEpisodes: suspend (seriesId: String, seasonId: String) -> Set<String>,
) {
    val seasonId = data.selectedSeasonId ?: return
    val listed by produceState<Set<String>?>(null, data.series.id, seasonId, data.serverLoads) {
        if (data.serverLoads == 0) return@produceState // the saved copy: asked once the server is there
        value = try {
            seasonEpisodes(data.series.id, seasonId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    val ids = listed
    val entities = if (ids != null) rows.filter { it.itemId in ids } else rows.filter { it.seasonId == seasonId }
    // Until the list is in, or if it can't be had, 0: the season never looks complete.
    val total = ids?.let { maxOf(it.size, entities.size) } ?: 0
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
    val total = rememberEpisodeTotal(seriesId, data.serverLoads, entities) { episodeCount(seriesId) }
    GroupDownloadButton(
        "Download series", entities, total,
        onDownloadAll = { actions.downloadSeries(seriesId) },
        onDeleteAll = { actions.deleteSeries(seriesId) },
        tag = "download.series",
    )
}

/**
 * The episode total for a group button: the server's [count] once it answers, asked again with each
 * load of the series ([serverLoads]). Until then, or if it fails, 0: the group never looks complete, so its download button stays.
 */
@Composable
private fun rememberEpisodeTotal(key: String, serverLoads: Int, entities: List<DownloadEntity>, count: suspend () -> Int): Int {
    val answer by produceState<Int?>(null, key, serverLoads) {
        if (serverLoads == 0) return@produceState // the saved copy: asked once the server is there
        value = try {
            count()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    return answer?.let { maxOf(it, entities.size) } ?: 0
}

/** Shows why a download action failed. */
@Composable
fun DownloadErrors(actions: DownloadActions, modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    LaunchedEffect(actions) { actions.errors.collect { host.showSnackbar(it) } }
    // Above the bottom bar and clear of the sides, wherever the screen's content insets say.
    SnackbarHost(host, modifier.padding(LocalContentInsets.current.withoutTop()))
}

package dev.jellyfinrust.client.ui.downloads

import dev.jellyfinrust.client.ui.components.contentPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import dev.jellyfinrust.client.ui.navigation.CompactDownloadsBelow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.ui.components.DownloadButton
import dev.jellyfinrust.client.ui.components.EmptyView
import dev.jellyfinrust.client.ui.components.LoadableContent
import dev.jellyfinrust.client.ui.components.Poster
import dev.jellyfinrust.client.ui.components.downloadPercent
import dev.jellyfinrust.client.ui.details.formatBytes
import okio.Path.Companion.toPath

@Composable
fun DownloadsScreen(
    model: DownloadsModel,
    remotePoster: (itemId: String) -> Any?,
    onPlay: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String) -> Unit,
    /** Deletes these downloads: a show's row passes the finished episodes it lists, not its downloads in progress. */
    onDeleteAll: (List<String>) -> Unit,
) {
    val state by model.state.collectAsState()
    val expanded by model.expanded.collectAsState()
    LoadableContent(state, onRetry = {}) { downloads ->
        DownloadsContent(
            downloads,
            // A saved poster works offline; until a download finishes, the server's copy shows.
            poster = { id -> downloads.posters[id]?.toPath() ?: remotePoster(id) },
            expanded = expanded,
            onToggleSeries = model::toggleSeries,
            onPlay = onPlay, onPause = onPause, onResume = onResume, onCancel = onCancel, onDelete = onDelete, onDeleteAll = onDeleteAll,
        )
    }
}

/** In progress, then Movies, then Shows (a show expands to its seasons and episodes). */
@Composable
fun DownloadsContent(
    state: DownloadsState,
    poster: (itemId: String) -> Any?,
    expanded: Set<String>,
    onToggleSeries: (String) -> Unit,
    onPlay: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDeleteAll: (List<String>) -> Unit,
) {
    if (state.isEmpty) {
        Box(Modifier.fillMaxSize().testTag("screen.downloads")) {
            EmptyView("Nothing downloaded yet. Use Download on a movie or series.")
        }
        return
    }
    val button: @Composable (DownloadEntity) -> Unit = { row ->
        DownloadButton(
            row.itemId, row, onDownload = {}, onPause = { onPause(row.itemId) }, onResume = { onResume(row.itemId) },
            onCancel = { onCancel(row.itemId) }, onDelete = { onDelete(row.itemId) }, actionsOnly = true,
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // On a phone the seasons and episodes indent less and the page margin shrinks, or the titles get a few letters.
    val compact = maxWidth < CompactDownloadsBelow
    val indent = if (compact) 16.dp else 72.dp
    LazyColumn(
        Modifier.fillMaxSize().testTag("screen.downloads"),
        contentPadding = contentPadding(PaddingValues(horizontal = if (compact) 16.dp else 24.dp, vertical = 16.dp)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "title") { Text("Downloads", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 8.dp)) }
        if (state.active.isNotEmpty()) {
            section("In progress")
            items(state.active, key = { "active-${it.itemId}" }) { row -> ActiveRow(row, poster(row.itemId), button) }
        }
        if (state.movies.isNotEmpty()) {
            section("Movies")
            items(state.movies, key = { "movie-${it.itemId}" }) { row ->
                ItemRow(row.title, formatBytes(row.downloadedBytes), poster(row.itemId), "downloads.movie.${row.itemId}", { onPlay(row.itemId) }) { button(row) }
            }
        }
        if (state.series.isNotEmpty()) {
            section("Shows")
            for (group in state.series) {
                val id = group.container.itemId
                val open = id in expanded
                item(key = "series-$id") { SeriesRow(group, poster(id), open, { onToggleSeries(id) }, { onDeleteAll(group.episodes.map { it.itemId }) }) }
                if (!open) continue
                for (season in group.seasons) {
                    // Episodes group by season id, so it is unique within the show; only one group has none.
                    val seasonKey = season.seasonId ?: "$id-none"
                    item(key = "season-$seasonKey") {
                        Text(
                            season.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = indent, top = 8.dp, bottom = 4.dp).testTag("downloads.season.$seasonKey"),
                        )
                    }
                    items(season.episodes, key = { "episode-${it.itemId}" }) { row ->
                        Box(Modifier.padding(start = indent)) {
                            ItemRow(episodeLabel(row, withSeason = false), formatBytes(row.downloadedBytes), poster(row.itemId), "downloads.episode.${row.itemId}", { onPlay(row.itemId) }, wide = true) { button(row) }
                        }
                    }
                }
            }
        }
    }
    }
}

private fun LazyListScope.section(title: String) {
    item(key = "section-$title") {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
    }
}

/** `S1:E2 · Title` from the row's sort key (season × 10 000 + episode), or the title alone. */
private fun episodeLabel(row: DownloadEntity, withSeason: Boolean = true): String {
    if (row.kind != "Episode" || row.sortKey <= 0) return row.title
    val season = row.sortKey / 10_000
    val episode = row.sortKey % 10_000
    return if (withSeason) "S$season:E$episode · ${row.title}" else "E$episode · ${row.title}"
}

@Composable
private fun Thumb(model: Any?, title: String, wide: Boolean) {
    if (wide) {
        Box(Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (model != null) AsyncImage(model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    } else {
        Poster(model, title, Modifier.width(48.dp))
    }
}

@Composable
private fun ActiveRow(row: DownloadEntity, poster: Any?, button: @Composable (DownloadEntity) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("downloads.active.${row.itemId}"),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(poster, row.title, wide = false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(episodeLabel(row), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val percent = downloadPercent(row)
            val sizes = buildString {
                if (percent != null) append(percent).append("% · ")
                append(formatBytes(row.downloadedBytes))
                if (row.expectedBytes > 0) append(" of ").append(formatBytes(row.expectedBytes))
            }
            val (status, isError) = when (row.state) {
                DownloadState.Queued -> (row.error ?: "Waiting") to false
                DownloadState.Downloading -> sizes to false
                DownloadState.Paused -> "Paused · $sizes" to false
                DownloadState.Failed -> (row.error ?: "Download failed") to true
                DownloadState.Done -> "Downloaded" to false
            }
            Text(
                status, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (row.state == DownloadState.Downloading || row.state == DownloadState.Paused) {
                val bar = Modifier.fillMaxWidth().height(4.dp).testTag("downloads.active.${row.itemId}.bar")
                if (percent != null) LinearProgressIndicator(progress = { percent / 100f }, modifier = bar) else LinearProgressIndicator(bar)
            }
        }
        button(row)
    }
}

@Composable
private fun ItemRow(
    title: String,
    detail: String,
    poster: Any?,
    tag: String,
    onPlay: () -> Unit,
    wide: Boolean = false,
    actions: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = "Play", onClick = onPlay)
            .padding(vertical = 6.dp, horizontal = 4.dp).testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(poster, title, wide)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}

@Composable
private fun SeriesRow(group: SeriesGroup, poster: Any?, open: Boolean, onToggle: () -> Unit, onDelete: () -> Unit) {
    val id = group.container.itemId
    val episodes = group.episodes
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClickLabel = if (open) "Hide episodes" else "Show episodes", onClick = onToggle)
            .padding(vertical = 6.dp, horizontal = 4.dp).testTag("downloads.series.$id"),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(poster, group.container.title, wide = false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(group.container.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val count = if (episodes.size == 1) "1 episode" else "${episodes.size} episodes"
            Text(count, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(formatBytes(episodes.sumOf { it.downloadedBytes }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(if (open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        IconButton(onClick = onDelete, modifier = Modifier.size(36.dp).testTag("downloads.series.$id.delete")) {
            Icon(Icons.Filled.Delete, contentDescription = "Delete the downloaded episodes of ${group.container.title}", modifier = Modifier.size(20.dp))
        }
    }
}

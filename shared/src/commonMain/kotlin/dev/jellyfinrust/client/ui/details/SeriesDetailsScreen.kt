package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.ui.components.contentPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.unit.DpSize
import dev.jellyfinrust.client.ui.navigation.CompactEpisodeRowBelow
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import dev.jellyfinrust.client.playback.canRestart
import dev.jellyfinrust.client.ui.components.CornerBadge
import dev.jellyfinrust.client.ui.components.isPlayed
import dev.jellyfinrust.client.ui.components.watchedFraction
import dev.jellyfinrust.client.ui.theme.AppIcons
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.jellyfinrust.client.ui.components.UnavailableAlpha
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.ui.components.ErrorView
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.LoadableContent
import dev.jellyfinrust.client.ui.components.PullRefresh

@Composable
fun SeriesDetailsScreen(
    model: SeriesDetailsModel,
    backdropModel: (BaseItemDto) -> Any?,
    posterModel: (BaseItemDto) -> Any?,
    thumbModel: (BaseItemDto) -> Any?,
    onPlayEpisode: (BaseItemDto) -> Unit,
    onRestartEpisode: (BaseItemDto) -> Unit,
    seriesDownloadSlot: @Composable (SeriesData) -> Unit = {},
    seasonDownloadSlot: @Composable (SeriesData) -> Unit = {},
    episodeDownloadSlot: @Composable (BaseItemDto) -> Unit = {},
    available: (BaseItemDto) -> Boolean = { true },
) {
    val state by model.state.collectAsState()
    val refreshing by model.refreshing.collectAsState()
    LaunchedEffect(model) { model.onShown() }
    PullRefresh(refreshing, model::refresh) {
        LoadableContent(state, model::reload) { data ->
            SeriesDetailsContent(
                data, thumbModel, model::selectSeason, onPlayEpisode, model::retryEpisodes, model::loadMoreEpisodes,
                onRestartEpisode = onRestartEpisode,
                backdropModel = backdropModel(data.series), posterModel = posterModel(data.series),
                seriesDownloadSlot = { seriesDownloadSlot(data) }, seasonDownloadSlot = { seasonDownloadSlot(data) },
                episodeDownloadSlot = episodeDownloadSlot,
                available = available,
            )
        }
    }
}

@Composable
fun SeriesDetailsContent(
    data: SeriesData,
    thumbModel: (BaseItemDto) -> Any?,
    onSelectSeason: (String) -> Unit,
    onPlayEpisode: (BaseItemDto) -> Unit,
    onRetryEpisodes: () -> Unit = {},
    onLoadMoreEpisodes: () -> Unit = {},
    onRestartEpisode: (BaseItemDto) -> Unit = {},
    backdropModel: Any? = null,
    posterModel: Any? = null,
    seriesDownloadSlot: @Composable () -> Unit = {},
    seasonDownloadSlot: @Composable () -> Unit = {},
    episodeDownloadSlot: @Composable (BaseItemDto) -> Unit = {},
    /** Whether an episode can be played now; the rest are greyed (offline, not downloaded). */
    available: (BaseItemDto) -> Boolean = { true },
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val compact = maxWidth < CompactEpisodeRowBelow
    val gutter = if (compact) 16.dp else 32.dp
    LazyColumn(Modifier.fillMaxSize().testTag("screen.series"), contentPadding = contentPadding(PaddingValues(bottom = 32.dp))) {
        item(key = "header") { DetailsHeader(data.series, backdropModel, posterModel) { seriesDownloadSlot() } }
        item(key = "seasons") {
            Column(Modifier.padding(horizontal = gutter)) {
                LazyRow(Modifier.fillMaxWidth().testTag("series.seasons"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(data.seasons, key = { it.id }) { season ->
                        FilterChip(
                            selected = season.id == data.selectedSeasonId,
                            onClick = { onSelectSeason(season.id) },
                            label = { Text(season.name) },
                            modifier = Modifier.testTag("season.${season.name}"),
                        )
                    }
                }
                seasonDownloadSlot()
            }
        }
        when (val episodes = data.episodes) {
            Loadable.Opening -> {}
            Loadable.Loading -> item(key = "episodes-loading") {
                Box(Modifier.fillMaxWidth().padding(gutter), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            is Loadable.Failed -> item(key = "episodes-failed") {
                Box(Modifier.height(160.dp)) { ErrorView(episodes.message, onRetryEpisodes) }
            }
            is Loadable.Ready -> if (episodes.value.isEmpty()) {
                item(key = "episodes-empty") {
                    Text("No episodes yet", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(gutter))
                }
            } else {
                items(episodes.value, key = { it.id }) { episode ->
                    EpisodeRow(episode, thumbModel(episode), available(episode), compact, { onPlayEpisode(episode) }, { onRestartEpisode(episode) }) { episodeDownloadSlot(episode) }
                }
                if (data.moreEpisodes) {
                    // Composed only when scrolled near: asks for the next page then.
                    item(key = "episodes-more") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            if (data.moreEpisodesError != null) {
                                OutlinedButton(onClick = onLoadMoreEpisodes) { Text("Retry") }
                            } else {
                                LaunchedEffect(episodes.value.size) { onLoadMoreEpisodes() }
                                CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun EpisodeRow(episode: BaseItemDto, thumb: Any?, enabled: Boolean, compact: Boolean, onPlay: () -> Unit, onRestart: () -> Unit, downloadSlot: @Composable () -> Unit) {
    val gutter = if (compact) 16.dp else 32.dp
    val rowModifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else UnavailableAlpha).clickable(enabled = enabled, role = Role.Button, onClick = onPlay)
        .padding(horizontal = gutter, vertical = 10.dp).testTag("episode.${episode.id}")
    val stillSize = if (compact) DpSize(128.dp, 72.dp) else DpSize(160.dp, 90.dp)
    val still: @Composable () -> Unit = {
        EpisodeStill(episode, thumb, enabled, stillSize, onRestart)
    }
    val text: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            EpisodeTitleAndRuntime(episode)
            episode.overview?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) }
        }
    }
    if (compact) {
        // An icon-sized download control ends the title row, so the row stays as tall as the still; a wider one
        // (a status with its buttons) goes on a line of its own, or it would squeeze the title to a few letters.
        Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            still()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TitleWithAction(
                    title = { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { EpisodeTitleAndRuntime(episode) } },
                    action = downloadSlot,
                )
                episode.overview?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    } else {
        Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            still()
            text(Modifier.weight(1f))
            Box(Modifier.width(140.dp), contentAlignment = Alignment.CenterEnd) { downloadSlot() }
        }
    }
}

/** Controls up to this wide stay beside the title; wider ones go below it. */
private val InlineActionMaxWidth = 72.dp

@Composable
private fun TitleWithAction(title: @Composable () -> Unit, action: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Layout(content = { Box(Modifier.layoutId("title")) { title() }; Box(Modifier.layoutId("action")) { action() } }, modifier = modifier) { measurables, constraints ->
        val titleMeasurable = measurables.first { it.layoutId == "title" }
        val actionMeasurable = measurables.first { it.layoutId == "action" }
        val width = constraints.maxWidth
        val unconstrained = constraints.copy(minWidth = 0, minHeight = 0)
        val inline = actionMeasurable.maxIntrinsicWidth(constraints.maxHeight) <= InlineActionMaxWidth.roundToPx()
        if (inline) {
            val action = actionMeasurable.measure(unconstrained)
            val title = titleMeasurable.measure(unconstrained.copy(maxWidth = (width - action.width).coerceAtLeast(0)))
            layout(width, maxOf(title.height, action.height)) {
                title.placeRelative(0, 0)
                action.placeRelative(width - action.width, 0)
            }
        } else {
            val title = titleMeasurable.measure(unconstrained.copy(maxWidth = width))
            val action = actionMeasurable.measure(unconstrained.copy(maxWidth = width))
            layout(width, title.height + action.height) {
                title.placeRelative(0, 0)
                action.placeRelative(width - action.width, title.height)
            }
        }
    }
}

@Composable
private fun EpisodeTitleAndRuntime(episode: BaseItemDto) {
    Text(episodeLabel(episode), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    formatRuntime(episode.runTimeTicks)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun EpisodeStill(episode: BaseItemDto, thumb: Any?, enabled: Boolean, size: DpSize, onRestart: () -> Unit) {
    Box(Modifier.size(size).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (thumb != null) AsyncImage(thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        // The web's still: a check once watched, a bar along the bottom while partly watched.
        if (isPlayed(episode)) CornerBadge(Icons.Filled.Check, "episode.played.${episode.id}", Modifier.align(Alignment.TopEnd).padding(6.dp))
        // On the still, not beside the title: the title keeps its width on a narrow screen.
        if (canRestart(episode.userData)) {
            IconButton(
                onClick = onRestart,
                enabled = enabled,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = 10.dp).size(32.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape).testTag("episode.restart.${episode.id}"),
            ) {
                Icon(AppIcons.Replay, contentDescription = "Restart ${episodeLabel(episode)} from the beginning", tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
        watchedFraction(episode)?.let {
            LinearProgressIndicator(
                progress = { it },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).testTag("episode.progress.${episode.id}"),
            )
        }
    }
}

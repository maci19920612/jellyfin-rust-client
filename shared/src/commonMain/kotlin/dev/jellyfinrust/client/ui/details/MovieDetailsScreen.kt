package dev.jellyfinrust.client.ui.details

import androidx.compose.foundation.layout.padding
import dev.jellyfinrust.client.ui.components.contentPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.canRestart
import dev.jellyfinrust.client.playback.resumePositionMs
import dev.jellyfinrust.client.ui.theme.AppIcons
import androidx.compose.material3.OutlinedButton
import dev.jellyfinrust.client.ui.components.LoadableContent
import dev.jellyfinrust.client.ui.components.PullRefresh

@Composable
fun MovieDetailsScreen(
    model: MovieDetailsModel,
    backdropModel: (BaseItemDto) -> Any?,
    posterModel: (BaseItemDto) -> Any?,
    onPlay: (BaseItemDto) -> Unit,
    onRestart: (BaseItemDto) -> Unit,
    downloadSlot: @Composable (BaseItemDto) -> Unit,
) {
    val state by model.state.collectAsState()
    val refreshing by model.refreshing.collectAsState()
    LaunchedEffect(model) { model.onShown() }
    PullRefresh(refreshing, model::refresh) {
        LoadableContent(state, model::reload) { item ->
            MovieDetailsContent(item, backdropModel(item), posterModel(item), { onPlay(item) }, { onRestart(item) }) { downloadSlot(item) }
        }
    }
}

@Composable
fun MovieDetailsContent(
    item: BaseItemDto,
    backdropModel: Any?,
    posterModel: Any?,
    onPlay: () -> Unit,
    onRestart: () -> Unit = {},
    downloadSlot: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding()).testTag("screen.movie")) {
        DetailsHeader(item, backdropModel, posterModel) {
            // A button that doesn't fit goes to the next line whole rather than squeezing its label.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PlayButton(item, onPlay)
                // As the web's replay button beside Play, offered when there is a resume point to leave.
                if (canRestart(item.userData)) {
                    OutlinedButton(onClick = onRestart, modifier = Modifier.testTag("details.restart")) {
                        Icon(AppIcons.Replay, contentDescription = null)
                        Text("Restart")
                    }
                }
                downloadSlot()
            }
        }
    }
}

@Composable
fun PlayButton(item: BaseItemDto, onPlay: () -> Unit) {
    val positionMs = resumePositionMs(item.userData) // the same rule the player starts from
    Button(onClick = onPlay, modifier = Modifier.testTag("details.play")) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null)
        Text(if (positionMs > 0) "Resume ${formatPosition(positionMs)}" else "Play")
    }
}

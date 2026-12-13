package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.ui.details.formatPosition
import dev.jellyfinrust.client.ui.theme.AppIcons

@Composable
fun PlayerScreen(
    model: PlayerModel,
    surface: @Composable (VideoPlayer, Modifier) -> Unit,
    onClose: () -> Unit,
) {
    val ui by model.ui.collectAsState()
    val player by model.videoPlayer.collectAsState()
    PlayerContent(
        ui = ui,
        surface = { modifier -> player?.let { surface(it, modifier) } },
        onTogglePause = model::togglePause,
        onSeek = model::seekTo,
        onClose = {
            model.close()
            onClose()
        },
        onActivity = model::onUserActivity,
    )
}

/** The picture with an overlay: a title bar, and play/pause, the seek bar and the time at the bottom. */
@Composable
fun PlayerContent(
    ui: PlayerUi,
    surface: @Composable (Modifier) -> Unit,
    onTogglePause: () -> Unit,
    onSeek: (Long) -> Unit,
    onClose: () -> Unit,
    onActivity: () -> Unit = {},
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black).testTag("screen.player").pointerInput(onActivity) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent()
                    onActivity()
                }
            }
        },
    ) {
        surface(Modifier.fillMaxSize())
        val status = ui.player.status
        if (ui.error != null) {
            PlayerError(ui.error, onClose)
            TitleBar(ui.title, onClose, Modifier.align(Alignment.TopStart))
            return@Box
        }
        if (status == PlayerStatus.Idle || status == PlayerStatus.Loading || status == PlayerStatus.Buffering) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("player.loading"), color = Color.White)
        }
        if (ui.controlsVisible) {
            TitleBar(ui.title, onClose, Modifier.align(Alignment.TopStart))
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().background(BOTTOM_SCRIM).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlayPauseButton(status, onTogglePause)
                SeekBar(ui, onSeek, Modifier.weight(1f))
                TimeLabel(ui)
            }
        }
    }
}

@Composable
private fun TitleBar(title: String, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().background(TOP_SCRIM).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose, modifier = Modifier.testTag("player.close")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close the player", tint = Color.White)
        }
        Text(
            title, color = Color.White, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
internal fun PlayPauseButton(status: PlayerStatus, onTogglePause: () -> Unit) {
    val playing = status == PlayerStatus.Playing || status == PlayerStatus.Buffering
    IconButton(onClick = onTogglePause, modifier = Modifier.testTag("player.playPause")) {
        Icon(
            if (playing) AppIcons.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (playing) "Pause" else "Play",
            tint = Color.White,
        )
    }
}

/** Shows where a drag would seek to while dragging, and seeks once on release. */
@Composable
internal fun SeekBar(ui: PlayerUi, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val duration = ui.player.durationMs.coerceAtLeast(1).toFloat()
    val state = remember(duration) { SliderState(0f, 0, 0f..duration) }
    state.value = dragged ?: ui.player.positionMs.toFloat().coerceIn(0f, duration)
    Slider(
        state = state,
        onValueChange = { dragged = it },
        onValueChangeFinished = {
            dragged?.let { onSeek(it.toLong()) }
            dragged = null
        },
        enabled = ui.player.durationMs > 0,
        modifier = modifier.testTag("player.seek"),
    )
}

@Composable
internal fun TimeLabel(ui: PlayerUi) {
    Text(
        "${formatPosition(ui.player.positionMs)} / ${formatPosition(ui.player.durationMs)}",
        color = Color.White,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag("player.time"),
    )
}

@Composable
private fun PlayerError(message: String, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(message, color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("player.error"))
            OutlinedButton(onClick = onClose) { Text("Back", color = Color.White) }
        }
    }
}

private val TOP_SCRIM = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))
private val BOTTOM_SCRIM = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))

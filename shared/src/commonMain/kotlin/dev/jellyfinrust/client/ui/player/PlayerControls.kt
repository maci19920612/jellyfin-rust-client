package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.ui.details.formatPosition
import dev.jellyfinrust.client.ui.theme.AppIcons
import kotlin.math.roundToInt

/**
 * The bottom bar: play/pause, the seek bar and time, mute and volume, the audio and subtitle menus
 * (each shown only when there is something to pick), and fullscreen.
 */
@Composable
fun PlayerControls(
    ui: PlayerUi,
    onAction: (PlayerAction) -> Unit,
    onSeekTo: (Long) -> Unit,
    onSelectAudio: (Int) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onVolume: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onMenuOpenChanged: (Boolean) -> Unit = {},
) {
    val player = ui.player
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val playing = player.status == PlayerStatus.Playing || player.status == PlayerStatus.Buffering
        ControlButton(
            if (playing) AppIcons.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", "player.playPause",
        ) { onAction(PlayerAction.TogglePause) }
        SeekBar(player.positionMs, player.durationMs, onSeekTo, Modifier.weight(1f))
        Text(
            "${formatPosition(player.positionMs)} / ${formatPosition(player.durationMs)}",
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("player.time"),
        )
        ControlButton(
            if (player.muted) AppIcons.VolumeOff else AppIcons.VolumeUp, if (player.muted) "Unmute" else "Mute", "player.mute",
        ) { onAction(PlayerAction.ToggleMute) }
        VolumeSlider(player.volume, onVolume)
        if (player.audioTracks.isNotEmpty()) {
            TrackMenu(AppIcons.Audiotrack, "Audio track", "player.audioMenu", onMenuOpenChanged) { dismiss ->
                for (track in player.audioTracks) {
                    TrackItem(track.label(), track.selected, "player.audio.${track.id}") {
                        dismiss()
                        onSelectAudio(track.id)
                    }
                }
            }
        }
        if (player.subtitleTracks.isNotEmpty()) {
            TrackMenu(AppIcons.Subtitles, "Subtitles", "player.subtitleMenu", onMenuOpenChanged) { dismiss ->
                TrackItem("Off", player.subtitleTracks.none(Track::selected), "player.subtitle.off") {
                    dismiss()
                    onSelectSubtitle(null)
                }
                for (track in player.subtitleTracks) {
                    TrackItem(track.label(), track.selected, "player.subtitle.${track.id}") {
                        dismiss()
                        onSelectSubtitle(track.id)
                    }
                }
            }
        }
        ControlButton(
            if (ui.fullscreen) AppIcons.FullscreenExit else AppIcons.Fullscreen,
            if (ui.fullscreen) "Leave fullscreen" else "Fullscreen",
            "player.fullscreen",
        ) { onAction(PlayerAction.ToggleFullscreen) }
    }
}

@Composable
private fun ControlButton(icon: ImageVector, description: String, tag: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag(tag)) {
        Icon(icon, contentDescription = description, tint = Color.White)
    }
}

/** Shows where a drag would seek to while dragging, and seeks once on release. */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val duration = durationMs.coerceAtLeast(1).toFloat()
    val state = remember(duration) { SliderState(0f, 0, 0f..duration) }
    state.value = dragged ?: positionMs.toFloat().coerceIn(0f, duration)
    Slider(
        state = state,
        onValueChange = { dragged = it },
        onValueChangeFinished = {
            dragged?.let { onSeek(it.toLong()) }
            dragged = null
        },
        enabled = durationMs > 0,
        modifier = modifier.testTag("player.seek"),
    )
}

/** The volume follows the drag at once. */
@Composable
private fun VolumeSlider(volume: Int, onVolume: (Int) -> Unit) {
    val state = remember { SliderState(volume.toFloat(), 0, 0f..100f) }
    state.value = volume.toFloat()
    Slider(
        state = state,
        onValueChange = { onVolume(it.roundToInt()) },
        modifier = Modifier.width(100.dp).testTag("player.volume"),
    )
}

/** Reports [onOpenChanged] when it opens and closes, and when it leaves the screen while open. */
@Composable
private fun TrackMenu(
    icon: ImageVector,
    description: String,
    tag: String,
    onOpenChanged: (Boolean) -> Unit,
    items: @Composable (dismiss: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val currentOnOpenChanged by rememberUpdatedState(onOpenChanged)
    fun setOpen(value: Boolean) {
        if (value == open) return
        open = value
        currentOnOpenChanged(value)
    }
    DisposableEffect(Unit) {
        onDispose { if (open) currentOnOpenChanged(false) }
    }
    Box {
        ControlButton(icon, description, tag) { setOpen(true) }
        DropdownMenu(expanded = open, onDismissRequest = { setOpen(false) }) {
            items { setOpen(false) }
        }
    }
}

@Composable
private fun TrackItem(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        leadingIcon = {
            // The check is a state of the item, not its name: a description here would replace the
            // label for screen readers ("Selected" instead of "English").
            if (selected) Icon(Icons.Filled.Check, contentDescription = null) else Box(Modifier.size(24.dp))
        },
        modifier = Modifier.testTag(tag).semantics { this.selected = selected },
    )
}

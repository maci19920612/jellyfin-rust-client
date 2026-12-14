package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SliderDefaults
import dev.jellyfinrust.client.ui.theme.JfColors
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.unit.Dp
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
 * The bottom bar, laid out as the web player's: the seek row (elapsed, seek bar, what is left),
 * then, for an episode, previous (disabled on the first), rewind, play/pause, fast-forward and
 * next (disabled on the last), the end time on the left, and the subtitle and audio
 * menus (each only when there is something to pick), volume and fullscreen on the right.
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
    now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    val player = ui.player
    val remainingMs = (player.durationMs - player.positionMs).coerceAtLeast(0)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // The web's rules for narrow bars (styles.css): up to 820 px the end time goes and the volume
        // slider shrinks to 68, up to 720 the slider goes too. Without them the fullscreen button fits.
        val barWidth = maxWidth
        val phone = barWidth <= PHONE_BAR
        val showEndsAt = barWidth > WIDE_BAR
        val volumeWidth = when {
            barWidth > WIDE_BAR -> 100.dp
            barWidth > MEDIUM_BAR -> 68.dp
            else -> null
        }
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)) {
            Row(Modifier.swallowTaps(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TimeText(formatPosition(player.positionMs), "player.time")
                SeekBar(player.positionMs, player.durationMs, onSeekTo, Modifier.weight(1f))
                TimeText("-" + formatPosition(remainingMs), "player.remaining")
            }
            val playing = player.status == PlayerStatus.Playing || player.status == PlayerStatus.Buffering
            val primary: @Composable () -> Unit = {
                if (!ui.isEpisode) {
                    // As the web: anything but an episode has Restart where an episode has Previous.
                    ControlButton(AppIcons.SkipPrevious, "Restart", "player.restart") { onSeekTo(0) }
                } else {
                    ControlButton(
                        AppIcons.SkipPrevious, ui.previous?.let { "Previous episode: ${it.label}" } ?: "No previous episode", "player.previous",
                        enabled = ui.previous != null,
                    ) { onAction(PlayerAction.PreviousEpisode) }
                }
                ControlButton(AppIcons.FastRewind, "Rewind 10 seconds", "player.rewind") { onAction(PlayerAction.SeekBy(-REWIND_MS)) }
                ControlButton(
                    if (playing) AppIcons.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", "player.playPause",
                ) { onAction(PlayerAction.TogglePause) }
                ControlButton(AppIcons.FastForward, "Fast-forward 30 seconds", "player.fastForward") { onAction(PlayerAction.SeekBy(FAST_FORWARD_MS)) }
                if (ui.isEpisode) {
                    ControlButton(
                        AppIcons.SkipNext, ui.next?.let { "Next episode: ${it.label}" } ?: "No next episode", "player.next",
                        enabled = ui.next != null,
                    ) { onAction(PlayerAction.NextEpisode) }
                }
            }
            val secondary: @Composable () -> Unit = {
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
                ControlButton(
                    if (player.muted) AppIcons.VolumeOff else AppIcons.VolumeUp, if (player.muted) "Unmute" else "Mute", "player.mute",
                ) { onAction(PlayerAction.ToggleMute) }
                if (volumeWidth != null) VolumeSlider(player.volume, onVolume, volumeWidth)
                ControlButton(
                    if (ui.fullscreen) AppIcons.FullscreenExit else AppIcons.Fullscreen,
                    if (ui.fullscreen) "Leave fullscreen" else "Fullscreen",
                    "player.fullscreen",
                ) { onAction(PlayerAction.ToggleFullscreen) }
            }
            if (phone) {
                // The web's phone layout (max-width 640px): the main buttons centred on one row, the side ones spread across a second.
                Row(Modifier.fillMaxWidth().swallowTaps(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) { primary() }
                Row(Modifier.fillMaxWidth().swallowTaps(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) { secondary() }
            } else {
                Row(Modifier.fillMaxWidth().swallowTaps(), verticalAlignment = Alignment.CenterVertically) {
                    primary()
                if (showEndsAt && player.durationMs > 0) {
                    Text(
                        endsAtLabel(now(), remainingMs),
                        color = Color.White, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 12.dp).testTag("player.endsAt"),
                    )
                }
                    Spacer(Modifier.weight(1f))
                    secondary()
                }
            }
        }
    }
}

@Composable
private fun TimeText(text: String, tag: String) {
    Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag(tag))
}

/** "Ends at 11:22 PM": when playing on from now would reach the end, to the minute. */
fun endsAtLabel(nowMs: Long, remainingMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String {
    val end = Instant.fromEpochMilliseconds(nowMs + remainingMs).toLocalDateTime(zone)
    val hour12 = if (end.hour % 12 == 0) 12 else end.hour % 12
    val minute = end.minute.toString().padStart(2, '0')
    return "Ends at $hour12:$minute ${if (end.hour < 12) "AM" else "PM"}"
}

private val WIDE_BAR = 820.dp
private val MEDIUM_BAR = 720.dp
private val PHONE_BAR = 640.dp
private const val REWIND_MS = 10_000L
private const val FAST_FORWARD_MS = 30_000L

@Composable
private fun ControlButton(icon: ImageVector, description: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Icon(icon, contentDescription = description, tint = if (enabled) Color.White else Color.White.copy(alpha = 0.38f))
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
        colors = WebSliderColors,
        thumb = { WebThumb() },
        track = { WebTrack(it.value / duration) },
        modifier = modifier.height(20.dp).testTag("player.seek"),
    )
}

/** The volume follows the drag at once. */
@Composable
private fun VolumeSlider(volume: Int, onVolume: (Int) -> Unit, width: Dp) {
    val state = remember { SliderState(volume.toFloat(), 0, 0f..100f) }
    state.value = volume.toFloat()
    Slider(
        state = state,
        onValueChange = { onVolume(it.roundToInt()) },
        colors = WebSliderColors,
        thumb = { WebThumb() },
        track = { WebTrack(it.value / 100f) },
        modifier = Modifier.width(width).height(20.dp).testTag("player.volume"),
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

/** The web player's sliders: a thin accent track on a faint one, and a small round thumb. */
private val WebSliderColors
    @Composable get() = SliderDefaults.colors(
        thumbColor = JfColors.Accent,
        activeTrackColor = JfColors.Accent,
        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
        disabledThumbColor = Color.White.copy(alpha = 0.4f),
        disabledInactiveTrackColor = Color.White.copy(alpha = 0.15f),
    )

@Composable
private fun WebThumb() {
    Box(Modifier.size(14.dp).background(JfColors.Accent, CircleShape))
}

@Composable
private fun WebTrack(value: Float) {
    val fraction = value.coerceIn(0f, 1f)
    Box(Modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f), RoundedCornerShape(2.dp))) {
        Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(JfColors.Accent, RoundedCornerShape(2.dp)))
    }
}

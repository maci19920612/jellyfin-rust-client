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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.SideEffect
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
import dev.jellyfinrust.client.playback.MenuTrack
import dev.jellyfinrust.client.playback.audioMenu
import dev.jellyfinrust.client.playback.subtitleMenu
import dev.jellyfinrust.client.ui.details.formatPosition
import dev.jellyfinrust.client.ui.theme.AppIcons
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.Constraints
import dev.jellyfinrust.client.playback.sheetRequestSize
import dev.jellyfinrust.client.playback.tileDraw
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import androidx.compose.runtime.LaunchedEffect
import dev.jellyfinrust.client.playback.sheetsToPreload
import dev.jellyfinrust.client.playback.Trickplay
import dev.jellyfinrust.client.playback.TrickplayTile
import dev.jellyfinrust.client.playback.pickTrickplayWidth
import dev.jellyfinrust.client.playback.tileAt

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
    onSeekBarActive: (Boolean) -> Unit = {},
    onSleepTimer: (Int?) -> Unit = {},
    now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** The playing position. Read lazily, deep in the bar and the time texts, so a tick redraws just those. */
    positionMs: () -> Long = { ui.player.positionMs },
) {
    val player = ui.player
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Inside the subcomposed content, where a position read would recompose the whole bar.
        SideEffect { composedProbe?.invoke() }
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
                TimeText({ formatPosition(positionMs()) }, "player.time")
                SeekBar(positionMs, player.durationMs, onSeekTo, ui.trickplay, onSeekBarActive, Modifier.weight(1f))
                TimeText({ "-" + formatPosition((player.durationMs - positionMs()).coerceAtLeast(0)) }, "player.remaining")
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
                val subtitles = remember(ui.streams, player.subtitleTracks, ui.unloadedSubtitles) { subtitleMenu(ui.streams, player.subtitleTracks) + ui.unloadedSubtitles }
                val audioTracks = remember(ui.streams, player.audioTracks, ui.audioChoices) { ui.audioChoices ?: audioMenu(ui.streams, player.audioTracks) }
                if (subtitles.isNotEmpty()) {
                    TrackMenu(AppIcons.Subtitles, "Subtitles", "player.subtitleMenu", onMenuOpenChanged) { dismiss ->
                        TrackItem("Off", subtitles.none(MenuTrack::selected), "player.subtitle.off") {
                            dismiss()
                            onSelectSubtitle(null)
                        }
                        for (track in subtitles) {
                            TrackItem(track.label, track.selected, "player.subtitle.${track.id}") {
                                dismiss()
                                onSelectSubtitle(track.id)
                            }
                        }
                    }
                }
                if (audioTracks.isNotEmpty()) {
                    TrackMenu(AppIcons.Audiotrack, "Audio Track", "player.audioMenu", onMenuOpenChanged) { dismiss ->
                        for (track in audioTracks) {
                            TrackItem(track.label, track.selected, "player.audio.${track.id}") {
                                dismiss()
                                onSelectAudio(track.id)
                            }
                        }
                    }
                }
                SleepMenu(ui.sleepDeadlineMs, ui.sleepMinutes, now, onSleepTimer, onMenuOpenChanged)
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
                if (showEndsAt && player.durationMs > 0) EndsAt(positionMs, player.durationMs, now)
                    Spacer(Modifier.weight(1f))
                    secondary()
                }
            }
        }
    }
}

/** Called after every composition of [PlayerControls]' bar (its subcomposed content); tests count it to see that position ticks don't reach it. */
internal var composedProbe: (() -> Unit)? = null

/** The text is read here, so a tick redraws this text and not the bar around it. */
@Composable
private fun TimeText(text: () -> String, tag: String) {
    Text(text(), color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag(tag))
}

@Composable
private fun EndsAt(positionMs: () -> Long, durationMs: Long, now: () -> Long) {
    Text(
        endsAtLabel(now(), (durationMs - positionMs()).coerceAtLeast(0)),
        color = Color.White, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(start = 12.dp).testTag("player.endsAt"),
    )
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
// The steps of the rewind and fast-forward buttons, here and in the system's media controls.
internal const val REWIND_MS = 10_000L
internal const val FAST_FORWARD_MS = 30_000L

@Composable
private fun ControlButton(icon: ImageVector, description: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Icon(icon, contentDescription = description, tint = if (enabled) Color.White else Color.White.copy(alpha = 0.38f))
    }
}

/**
 * Shows where a drag would seek to while dragging, and seeks once on release. With [trickplay] a
 * preview of the frame there floats above the thumb while dragging (touch, mouse or pen) and while
 * a mouse hovers over the bar, as the web player's does.
 */
@Composable
private fun SeekBar(positionMs: () -> Long, durationMs: Long, onSeek: (Long) -> Unit, trickplay: Trickplay?, onActive: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    // Per sheets: a hover seen before they went away (an episode switch) mustn't come back with the next ones.
    var hovered by remember(trickplay) { mutableStateOf<Float?>(null) }
    var left by remember { mutableStateOf(0f) }
    var width by remember { mutableStateOf(0) }
    val duration = durationMs.coerceAtLeast(1).toFloat()
    val state = remember(duration) { SliderState(0f, 0, 0f..duration) }
    state.value = dragged ?: positionMs().toFloat().coerceIn(0f, duration)
    val thumbInset = with(LocalDensity.current) { THUMB_INSET.toPx() }
    // The position the preview shows: under the thumb while dragging, else under a mouse over the bar.
    val previewFraction = dragged?.let { it / duration } ?: hovered
    // A hover or drag keeps the controls up (they would leave the Slider mid-drag, losing the seek).
    val active = dragged != null || hovered != null
    val currentOnActive by rememberUpdatedState(onActive)
    // Only a change is reported: leaving without a hover or drag (the controls hiding) must not count as activity.
    var reported by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (active != reported) {
            reported = active
            currentOnActive(active)
        }
    }
    DisposableEffect(Unit) { onDispose { if (reported) currentOnActive(false) } }
    Box(
        modifier
            .onGloballyPositioned {
                left = it.positionInWindow().x
                width = it.size.width
            }
            .then(
                if (trickplay == null) Modifier else Modifier.pointerInput(thumbInset, trickplay) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull() ?: continue
                            if (change.type != PointerType.Mouse && change.type != PointerType.Stylus) continue
                            hovered = hoverFraction(
                                event.type, change.type, change.position.x, change.position.y,
                                size.width.toFloat(), size.height.toFloat(), thumbInset,
                            )
                        }
                    }
                },
            ),
    ) {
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
            modifier = Modifier.fillMaxWidth().height(20.dp).testTag("player.seek"),
        )
        if (trickplay != null && previewFraction != null && durationMs > 0) {
            TrickplayPreview(
                trickplay, (previewFraction.coerceIn(0f, 1f) * durationMs).toLong(), previewFraction,
                barLeft = left, barWidth = width, thumbInset = thumbInset,
            )
        }
    }
}

private val THUMB_INSET = 7.dp

/**
 * Where the mouse or pen hovers the bar (0-1), or null when it doesn't. Only a position over the bar
 * hovers: a pressed drag also reports moves, and the release, outside it, and no Exit follows those.
 * A pen that lifts has left: one without hover support sends no Exit, so the hold on the controls
 * would never end.
 */
internal fun hoverFraction(type: PointerEventType, pointer: PointerType, x: Float, y: Float, width: Float, height: Float, inset: Float): Float? {
    val inside = type != PointerEventType.Exit && x in 0f..width && y in 0f..height
    if (!inside || (pointer == PointerType.Stylus && type == PointerEventType.Release)) return null
    return seekFraction(x, width, inset)
}

/** The position (0-1) a pointer [x] px into a bar [width] px wide points at: the thumb's centre runs from [inset] into the bar to [inset] before its end. */
internal fun seekFraction(x: Float, width: Float, inset: Float): Float {
    val track = width - 2 * inset
    return if (track <= 0f) 0f else ((x - inset) / track).coerceIn(0f, 1f)
}

/**
 * Where the preview's left edge goes, in px from the bar's left: its centre over position
 * [fraction] of the bar, kept inside a window [windowWidth] px wide ([barLeft] is the bar's place in it).
 */
internal fun previewLeft(fraction: Float, barLeft: Float, barWidth: Float, inset: Float, previewWidth: Float, windowWidth: Float): Float {
    val centre = inset + fraction.coerceIn(0f, 1f) * (barWidth - 2 * inset).coerceAtLeast(0f)
    val inWindow = (barLeft + centre - previewWidth / 2).coerceAtMost(windowWidth - previewWidth).coerceAtLeast(0f)
    return inWindow - barLeft
}

/**
 * As the web does, loads the sheet of the playing position and the next into the disk cache while
 * playing, so a drag finds them there. Nothing is decoded or kept in memory; it runs again only
 * when the playing sheet changes.
 */
@OptIn(ExperimentalCoilApi::class)
@Composable
internal fun PreloadSheets(trickplay: Trickplay, positionMs: () -> Long) {
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val info = remember(trickplay, windowWidth) { pickTrickplayWidth(trickplay.sheets, windowWidth * 0.2) } ?: return
    val playing = info.tileAt(positionMs()).sheet
    val context = LocalPlatformContext.current
    LaunchedEffect(trickplay, info, playing) {
        val loader = SingletonImageLoader.get(context)
        for (sheet in info.sheetsToPreload(positionMs())) {
            loader.enqueue(
                ImageRequest.Builder(context)
                    .data(trickplay.sheetUrl(info, sheet))
                    .decoderFactory(BlackholeDecoder.Factory())
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build(),
            )
        }
    }
}

/** The frame at [positionMs] and its time, above the seek bar. Sheets load as the position needs them. */
@Composable
private fun TrickplayPreview(trickplay: Trickplay, positionMs: Long, fraction: Float, barLeft: Float, barWidth: Int, thumbInset: Float) {
    val density = LocalDensity.current
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val windowDp = with(density) { windowWidth.toDp() }.value
    val info = remember(trickplay, windowWidth) { pickTrickplayWidth(trickplay.sheets, windowWidth * 0.2) } ?: return
    // As the web: the frame's own size, but no more than 45 % of the screen.
    val frameW = minOf(info.width.toFloat(), maxOf(80f, windowDp * 0.45f)).dp
    val frameH = frameW * info.height / info.width
    val tile = info.tileAt(positionMs)
    val (sheetW, sheetH) = sheetRequestSize(info, frameW.value, density.density)
    val context = LocalPlatformContext.current
    val url = trickplay.sheetUrl(info, tile.sheet)
    val request = remember(url, sheetW, sheetH) {
        ImageRequest.Builder(context)
            .data(url)
            // Decoded at the size its frames are shown at, never above the sheet's own pixels (a sheet is up to
            // 3200 px wide, 23 MB at 4 bytes a pixel), and in 2 bytes a pixel where the platform allows.
            .size(sheetW, sheetH)
            .cheapColors()
            .build()
    }
    val painter = rememberAsyncImagePainter(request, contentScale = ContentScale.FillBounds)
    Column(
        Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0, maxHeight = Constraints.Infinity))
                layout(0, 0) {
                    val x = previewLeft(fraction, barLeft, barWidth.toFloat(), thumbInset, placeable.width.toFloat(), windowWidth.toFloat())
                    placeable.place(x.roundToInt(), -placeable.height - 8.dp.roundToPx())
                }
            }
            .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
            .padding(4.dp)
            .clearAndSetSemantics {
                testTag = "player.preview"
                previewTile = tile
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(frameW, frameH).clipToBounds().testTag("player.preview.frame")) {
            val draw = tileDraw(info, tile, size.width, size.height)
            val sheet = Size(draw.sheetWidth, draw.sheetHeight)
            translate(draw.offsetX, draw.offsetY) {
                with(painter) { draw(sheet) }
            }
        }
        Text(formatPosition(positionMs), color = Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp).testTag("player.preview.time"))
    }
}

/** What the preview shows, for tests: the sheet, column and row of the frame. */
internal val PreviewTileKey = SemanticsPropertyKey<TrickplayTile>("PreviewTile")
private var SemanticsPropertyReceiver.previewTile by PreviewTileKey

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
    badge: @Composable () -> Unit = {},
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            ControlButton(icon, description, tag) { setOpen(true) }
            badge()
        }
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

/**
 * The sleep timer's menu: Off and the durations, the chosen one checked, and what is left. While a
 * timer runs, the button carries the time left as a badge and in its description. Only this
 * composable reads the clock, so the rest of the bar is not recomposed as the time passes.
 */
@Composable
private fun SleepMenu(deadlineMs: Long?, minutes: Int?, now: () -> Long, onSet: (Int?) -> Unit, onOpenChanged: (Boolean) -> Unit) {
    val left = if (deadlineMs == null) null else formatSleepRemaining(rememberSleepLeft(deadlineMs, now))
    TrackMenu(
        AppIcons.Bedtime, if (left == null) "Sleep timer" else "Sleep timer, $left left", "player.sleepMenu", onOpenChanged,
        badge = {
            if (left != null) {
                Text(
                    left, color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    modifier = Modifier.widthIn(min = 40.dp).testTag("player.sleep.badge").semantics { invisibleToUser() }, // the button's description already says it
                )
            }
        },
    ) { dismiss ->
        if (left != null) {
            Text("Stops in $left", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("player.sleep.remaining"))
        }
        TrackItem("Off", deadlineMs == null, "player.sleep.off") {
            dismiss()
            onSet(null)
        }
        for (option in SLEEP_TIMER_MINUTES) {
            TrackItem(sleepOptionLabel(option), deadlineMs != null && option == minutes, "player.sleep.$option") {
                dismiss()
                onSet(option)
            }
        }
    }
}

/** The time left to [deadlineMs], updated every second in the last minute and every 15 s before. */
@Composable
private fun rememberSleepLeft(deadlineMs: Long, now: () -> Long): Long {
    var left by remember(deadlineMs) { mutableStateOf((deadlineMs - now()).coerceAtLeast(0)) }
    val currentNow by rememberUpdatedState(now)
    LaunchedEffect(deadlineMs) {
        while (true) {
            left = (deadlineMs - currentNow()).coerceAtLeast(0)
            kotlinx.coroutines.delay(if (left < 60_000) 1_000L else 15_000L)
        }
    }
    return left
}

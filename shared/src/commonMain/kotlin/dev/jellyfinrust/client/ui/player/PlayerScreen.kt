package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import coil3.compose.AsyncImage
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JfColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.playback.subtitleLift

@Composable
fun PlayerScreen(
    model: PlayerModel,
    surface: @Composable (VideoPlayer, Modifier) -> Unit,
    onClose: () -> Unit,
    swipeLevels: SwipeLevels? = null,
    onKeepScreenOn: (Boolean) -> Unit = {},
) {
    // The position ticks every 250 to 500 ms; everything else in the state changes rarely. Split, so a tick
    // reaches only the seek bar and the time texts (which read it lazily), not the whole screen.
    val ui by remember(model) { model.ui.map { it.withoutPosition() }.distinctUntilChanged() }.collectAsState(model.ui.value.withoutPosition())
    val position by remember(model) { model.ui.map { it.player.positionMs }.distinctUntilChanged() }.collectAsState(model.ui.value.player.positionMs)
    val player by model.videoPlayer.collectAsState()
    val currentOnClose by rememberUpdatedState(onClose)
    val currentOnKeepScreenOn by rememberUpdatedState(onKeepScreenOn)
    val keepScreenOn = shouldKeepScreenOn(ui)
    LaunchedEffect(keepScreenOn) { currentOnKeepScreenOn(keepScreenOn) }
    DisposableEffect(Unit) { onDispose { currentOnKeepScreenOn(false) } }
    // The sleep timer ended playback and the app didn't exit: leave the player.
    LaunchedEffect(ui.sleepExpired) { if (ui.sleepExpired) currentOnClose() }
    // In place of the player and its picture, which is what keeps the screen on.
    val asked = ui.asksForNext
    if (asked != null) {
        return NextEpisodeQuestion(
            asked, onPlay = model::playAskedFor, onExit = { model.close(); onClose() },
            fullscreen = ui.fullscreen, onToggleFullscreen = { model.onAction(PlayerAction.ToggleFullscreen) },
            inPip = ui.inPip,
        )
    }
    var lift by remember { mutableStateOf(0f) }
    LaunchedEffect(player, lift) { player?.setSubtitleLift(lift) }
    PlayerContent(
        ui = ui,
        surface = { modifier -> player?.let { surface(it, modifier) } },
        onAction = { action ->
            if (action == PlayerAction.Close) {
                model.close()
                onClose()
            } else {
                model.onAction(action)
            }
        },
        onSeek = model::seekTo,
        onSelectAudio = model::selectAudio,
        onSelectSubtitle = model::selectSubtitle,
        onVolume = model::setVolume,
        onActivity = model::onUserActivity,
        onMenuOpenChanged = model::setMenuOpen,
        onSeekBarActive = model::setSeekBarActive,
        onSleepTimer = model::setSleepTimer,
        onLock = model::setLocked,
        onLevelSwipe = model::setLevelSwiping,
        onSubtitleLift = { lift = it },
        positionMs = { position },
        swipeLevels = swipeLevels,
    )
}

/** True only while a video plays, buffers, or loads — never when paused, ended, on an error, or asking about the next episode. */
internal fun shouldKeepScreenOn(ui: PlayerUi): Boolean =
    ui.error == null &&
        ui.asksForNext == null &&
        (ui.player.status == PlayerStatus.Playing ||
            ui.player.status == PlayerStatus.Buffering ||
            ui.player.status == PlayerStatus.Loading)

private fun PlayerUi.withoutPosition() = if (player.positionMs == 0L) this else copy(player = player.copy(positionMs = 0))

/**
 * The picture with an overlay: a title bar on top and [PlayerControls] at the bottom. Keys work
 * wherever focus is inside the player (see [playerKeyAction]).
 */
@Composable
fun PlayerContent(
    ui: PlayerUi,
    surface: @Composable (Modifier) -> Unit,
    onAction: (PlayerAction) -> Unit,
    onSeek: (Long) -> Unit,
    onSelectAudio: (Int) -> Unit = {},
    onSelectSubtitle: (Int?) -> Unit = {},
    onVolume: (Int) -> Unit = {},
    onActivity: () -> Unit = {},
    onMenuOpenChanged: (Boolean) -> Unit = {},
    onSeekBarActive: (Boolean) -> Unit = {},
    onSleepTimer: (Int?) -> Unit = {},
    /** A swipe that changes one of [swipeLevels] begins (true) or is over; the controls are hidden meanwhile. */
    onLevelSwipe: (Boolean) -> Unit = {},
    /** How far the subtitles must rise to clear the controls, 0 while those are hidden (see [subtitleLift]). */
    onSubtitleLift: (Float) -> Unit = {},
    /** The playing position, read lazily; [ui]'s own is used when none is given. */
    positionMs: () -> Long = { ui.player.positionMs },
    /** What swipes up and down on the picture change; null for no such swipes. */
    swipeLevels: SwipeLevels? = null,
    /** The lock button (true) and the unlock button (false). */
    onLock: (Boolean) -> Unit = {},
) {
    val inPip = ui.inPip
    // An error screen isn't locked: it holds the way out. In PiP the lock overlay stays hidden while keeping [ui.locked] for return.
    val locked = ui.locked && ui.error == null && !inPip
    // Whatever shows the controls (a touch, a pause, the next episode) doesn't while locked or in PiP.
    @Suppress("NAME_SHADOWING")
    val ui = if (locked || inPip) ui.copy(controlsVisible = false) else ui
    val lock = remember(locked) { PlayerLock() }
    val currentLocked by rememberUpdatedState(locked)
    val focus = remember { FocusRequester() }
    val fullscreen by rememberUpdatedState(ui.fullscreen)
    val currentOnAction by rememberUpdatedState(onAction)
    val currentOnActivity by rememberUpdatedState(onActivity)
    var levelSwiping by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf(false) }
    // Another finger may be on the seek bar, whose drag would end with the controls.
    val showControls = !inPip && ui.controlsVisible && (!levelSwiping || seeking)
    val controlsVisible by rememberUpdatedState(showControls)
    val swipes by rememberUpdatedState(swipeLevels != null && ui.error == null && !locked && !inPip && !ui.soundOnly)
    LaunchedEffect(Unit) { focus.requestFocus() }
    // A control that held focus (Tab, then Space) leaves with the controls, and focus would go
    // with it, taking the keys along: give it back to the player. The controls are the only other
    // focusable things here, so nothing else loses focus.
    LaunchedEffect(showControls) { if (!showControls) focus.requestFocus() }
    // Likewise a previous or next button that was focused and is disabled by a switch. A control
    // the user focused stays focused, and an open audio or subtitle menu holds the focus itself.
    var focusInside by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(ui.previous == null, ui.next == null) { if (!focusInside && !menuOpen) focus.requestFocus() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var controlsHeight by remember { mutableStateOf(0) }
    val lift = if (!showControls || ui.error != null || inPip) 0f
    else subtitleLift(controlsHeight, size.width, size.height, ui.player.videoWidth, ui.player.videoHeight)
    val currentOnSubtitleLift by rememberUpdatedState(onSubtitleLift)
    LaunchedEffect(lift) { currentOnSubtitleLift(lift) }
    Box(
        Modifier.fillMaxSize().onSizeChanged { size = it }.background(Color.Black).testTag("screen.player")
            .pointerHoverIcon(playerPointerIcon(ui))
            .onFocusChanged { focusInside = it.hasFocus }
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (locked) return@onPreviewKeyEvent lock.onKey(event) { onLock(false) }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val action = playerKeyAction(event.key, fullscreen, event.isShiftPressed) ?: return@onPreviewKeyEvent false
                currentOnAction(action)
                true
            }
            .pointerInput(Unit) {
                val pointer = PointerActivity()
                val touch = TouchActivity(viewConfiguration.touchSlop)
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val position = event.changes.firstOrNull()?.position
                        val moved = position != null && pointer.isActivity(event.type, position)
                        if (touch.isActivity(event, levelSwiping, mayBeSwipe = swipes && !controlsVisible) ?: moved) currentOnActivity()
                        // Clicking anywhere keeps the keys working after a menu took focus.
                        if (event.type == PointerEventType.Press) focus.requestFocus()
                    }
                }
            },
    ) {
        // The picture must add no semantics node (see PlatformServices.VideoSurface): accessibility
        // hit tests take the first child whose bounds contain the point, whatever is drawn on top,
        // so a full-size node here would take every press meant for the controls.
        // With sound only it goes, and with it what keeps the screen on.
        if (ui.soundOnly && ui.error == null) {
            // Between the bars, as they are always shown with it: a node under a button would take its presses (see above).
            val controls = with(LocalDensity.current) { controlsHeight.toDp() }
            InPlaceOfPicture(ui.title, ui.episodeTitle, ui.posterUrl, Modifier.fillMaxSize().padding(top = TITLE_BAR_HEIGHT, bottom = controls))
        } else {
            surface(Modifier.fillMaxSize())
        }
        // As on the web: a tap on the picture shows hidden controls, and toggles play/pause when
        // they were already shown. The touch shows the controls itself (see above), so whether they
        // were shown is read when the press starts. The controls sit above this layer and take
        // their own taps.
        if (!inPip) {
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val shownAtPress = controlsVisible
                        var moved = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            if (!change.pressed) {
                                // A swipe or drag is not a tap.
                                if (!moved && shownAtPress && !currentLocked) currentOnAction(PlayerAction.TogglePause)
                                break
                            }
                        }
                    }
                },
            ) {
                if (swipeLevels != null) {
                    LevelSwipes(
                        swipeLevels, ui.player.volume, ui.player.muted, onVolume,
                        onUnmute = { onAction(PlayerAction.ToggleMute) },
                        onSwiping = {
                            levelSwiping = it
                            onLevelSwipe(it)
                        },
                        enabled = ui.error == null && !locked && !ui.soundOnly,
                    )
                }
            }
        }
        val status = ui.player.status
        if (ui.error != null && inPip) {
            Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                Text(ui.error, color = Color.White, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.testTag("player.pipError"))
            }
            return@Box
        }
        if (ui.error != null) {
            // Under the title: on a low screen with large fonts, centred on the whole screen it would run into the lines.
            Column(Modifier.fillMaxSize()) {
                TitleBar(ui.title, ui.episodeTitle, { onAction(PlayerAction.Close) })
                PlayerError(ui.error, Modifier.weight(1f)) { onAction(PlayerAction.Close) }
            }
            return@Box
        }
        if (status == PlayerStatus.Idle || status == PlayerStatus.Loading || status == PlayerStatus.Buffering || ui.waitsForNext) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("player.loading"), color = Color.White)
        }
        // While playing, also with the controls hidden, as the web does: a drag then finds its sheets cached.
        ui.trickplay?.let { PreloadSheets(it, positionMs) }
        if (locked) PlayerLockLayer(lock, ended = status == PlayerStatus.Ended, onUnlock = { onLock(false) })
        if (showControls) {
            TitleBar(ui.title, ui.episodeTitle, { onAction(PlayerAction.Close) }, Modifier.align(Alignment.TopStart)) {
                if (ui.soundOnlySupported && !ui.silent) {
                    SoundOnlyButton(ui.soundOnly) { onAction(PlayerAction.ToggleSoundOnly) }
                }
                if (ui.pipSupported && !ui.soundOnly) {
                    PipButton { onAction(PlayerAction.EnterPip) }
                }
                LockButton { onLock(true) }
            }
            PlayerControls(
                ui, onAction, onSeek, onSelectAudio, onSelectSubtitle, onVolume,
                Modifier.align(Alignment.BottomStart).onSizeChanged { controlsHeight = it.height }.background(BOTTOM_SCRIM),
                { open ->
                    menuOpen = open
                    onMenuOpenChanged(open)
                },
                onSeekBarActive = { active ->
                    seeking = active
                    onSeekBarActive(active)
                },
                onSleepTimer = onSleepTimer,
                positionMs = positionMs,
            )
        }
    }
}

/** Takes the taps that land on empty parts of a bar, so they don't reach the picture underneath (as the web's bars do). */
internal fun Modifier.swallowTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }

/**
 * One line for [title] and one for [episodeTitle], which end in dots when they are too long (screen readers get
 * them in full). The scrim is dark behind both, for a bright picture, and fades below. The buttons stay at the top
 * with large fonts too: the lock button is where the unlock button comes.
 */
@Composable
private fun TitleBar(
    title: String,
    episodeTitle: String?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    end: @Composable () -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().background(TOP_SCRIM).swallowTaps().padding(horizontal = 8.dp, vertical = 8.dp)) {
            IconButton(onClick = onClose, modifier = Modifier.testTag("player.close")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close the player", tint = Color.White)
            }
            // At least as high as the button, so that a short title is level with the arrow.
            Column(Modifier.padding(start = 4.dp).weight(1f).heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
                Text(
                    title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("player.title"),
                )
                if (episodeTitle != null) {
                    Text(
                        episodeTitle, color = Color.White, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("player.episodeTitle"),
                    )
                }
            }
            end()
        }
        Box(Modifier.fillMaxWidth().height(24.dp).background(TOP_SCRIM_FADE))
    }
}

@Composable
private fun SoundOnlyButton(enabled: Boolean, onToggle: () -> Unit) {
    IconToggleButton(
        checked = enabled,
        onCheckedChange = { onToggle() },
        modifier = Modifier
            .testTag("player.soundOnly")
            .semantics { stateDescription = if (enabled) "On" else "Off" },
    ) {
        Box(
            Modifier
                .then(if (enabled) Modifier.background(JfColors.Accent, CircleShape) else Modifier)
                .padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(AppIcons.Headphones, contentDescription = "Sound only", tint = Color.White)
        }
    }
}

@Composable
private fun PipButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("player.pip")) {
        Icon(AppIcons.PictureInPictureAlt, contentDescription = "Picture in picture", tint = Color.White)
    }
}

/** What is shown while only the sound plays: the poster, or the title where there is none or it can't be loaded. */
@Composable
private fun InPlaceOfPicture(title: String, episodeTitle: String?, posterUrl: String?, modifier: Modifier = Modifier) {
    var failed by remember(posterUrl) { mutableStateOf(false) }
    Box(modifier.padding(horizontal = 32.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        if (posterUrl != null && !failed) {
            AsyncImage(
                model = posterUrl,
                contentDescription = null, // the title bar says what plays
                contentScale = ContentScale.Fit,
                onError = { failed = true },
                modifier = Modifier.heightIn(max = 360.dp).aspectRatio(2f / 3f, matchHeightConstraintsFirst = true).testTag("player.soundOnlyPoster"),
            )
        } else {
            Column(Modifier.testTag("player.soundOnlyTitle"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (episodeTitle != null) {
                    Text(episodeTitle, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The title bar without its fade: the buttons and the padding around them. */
private val TITLE_BAR_HEIGHT = 64.dp

@Composable
private fun PlayerError(message: String, modifier: Modifier = Modifier, onClose: () -> Unit) {
    Box(modifier.fillMaxSize().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
        // It scrolls when it is too long for the room, so that the button can always be reached.
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(message, color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("player.error"))
            OutlinedButton(onClick = onClose) { Text("Back", color = Color.White) }
        }
    }
}

private val TOP_SCRIM = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Black.copy(alpha = 0.55f)))
private val TOP_SCRIM_FADE = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))
private val BOTTOM_SCRIM = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))

package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JfColors
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** The strips along the window's edges where the system's own gestures begin. Tests supply their own. */
val LocalGestureInsets = staticCompositionLocalOf<WindowInsets?> { null }

/** At least [MIN_EDGE] on every side: the system tells of no strip where it has hidden its bars, but a swipe there still brings them back. */
@Composable
private fun swipeEdges(): WindowInsets =
    (LocalGestureInsets.current ?: WindowInsets.systemGestures).union(WindowInsets(MIN_EDGE, MIN_EDGE, MIN_EDGE, MIN_EDGE))

/**
 * Swipes up and down on the picture, as in VLC: on the left half they change the screen's
 * brightness, on the right half the volume, and an indicator on that side shows the level. Only for fingers and
 * pens; a mouse drag does nothing.
 *
 * It goes inside the layer that takes the picture's taps, and takes only the drags it follows
 * (consumes them, so they are no taps); every other touch goes on to that layer. A touch that begins at an
 * edge of the window is the system's. When not [enabled] nothing is taken and a swipe on its way
 * ends, but the brightness stays; it goes back to the system's level when this leaves the screen.
 */
@Composable
internal fun LevelSwipes(
    levels: SwipeLevels,
    /** The player's own volume (0 to 100), changed where the device's can't be. */
    volume: Int,
    muted: Boolean,
    onVolume: (Int) -> Unit,
    /** The volume is swiped up while the player is muted. */
    onUnmute: () -> Unit,
    /** A swipe begins (true) or is over. */
    onSwiping: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val currentVolume by rememberUpdatedState(volume)
    val currentMuted by rememberUpdatedState(muted)
    val currentOnVolume by rememberUpdatedState(onVolume)
    val currentOnUnmute by rememberUpdatedState(onUnmute)
    val currentOnSwiping by rememberUpdatedState(onSwiping)
    var swiping by remember { mutableStateOf(false) }
    // Counted, as a flick may begin and end between two compositions, which see no change of [swiping] then.
    var swipes by remember { mutableStateOf(0) }
    var shown by remember { mutableStateOf<ShownLevel?>(null) }
    LaunchedEffect(swiping, swipes) {
        if (swiping) return@LaunchedEffect
        delay(INDICATOR_LINGERS_MS)
        shown = null
    }
    DisposableEffect(levels) { onDispose { levels.brightness.reset() } }

    fun startLevel(brightness: Boolean): Float = when {
        brightness -> levels.brightness.get()
        levels.deviceVolume != null -> levels.deviceVolume.get()
        else -> currentVolume / 100f
    }

    fun apply(brightness: Boolean, percent: Int): Float = when {
        brightness -> levels.brightness.set(percent / 100f)
        levels.deviceVolume != null -> levels.deviceVolume.set(percent / 100f)
        else -> {
            currentOnVolume(percent)
            percent / 100f
        }
    }

    Box(modifier.fillMaxSize()) {
        if (enabled) {
            // No semantics here either: a full-size node would hide the controls from screen readers (see PlayerContent).
            Box(
                Modifier.fillMaxSize().windowInsetsPadding(swipeEdges()).pointerInput(levels) {
                    detectVerticalSwipes(
                        onEnd = {
                            swiping = false
                            currentOnSwiping(false)
                        },
                    ) { start ->
                        val brightness = start.x < size.width / 2f
                        val level = startLevel(brightness)
                        // The whole range is about the height of the picture: the shorter side, whichever way the device is held.
                        val drag = LevelDrag(level, minOf(size.width, size.height).toFloat())
                        var travelled = 0f
                        var unmuted = false
                        shown = ShownLevel(brightness, level)
                        swiping = true
                        currentOnSwiping(true)
                        swipes++
                        return@detectVerticalSwipes { dy ->
                            travelled += dy
                            // By the finger, not the level: at full volume that can't rise.
                            if (!brightness && currentMuted && !unmuted && travelled < 0) {
                                unmuted = true
                                currentOnUnmute()
                            }
                            if (drag.move(dy)) shown = ShownLevel(brightness, apply(brightness, drag.percent))
                        }
                    }
                },
            )
        }
        shown?.let {
            // On the side of the swipe. The app keeps the whole player clear of the system bars and the display cutout.
            val side = if (it.brightness) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight
            LevelIndicator(it, muted, Modifier.align(side).padding(horizontal = 24.dp, vertical = 16.dp))
        }
    }
}

/** A level that follows a finger: [range] px up is the way from none to full. */
internal class LevelDrag(start: Float, private val range: Float) {
    private var level = start.coerceIn(0f, 1f)

    /** The level in whole percents, so that a slow drag doesn't set the same one again and again. */
    var percent = (level * 100).roundToInt()
        private set

    /** The finger moved [dy] px (down is positive); answers whether [percent] changed. */
    fun move(dy: Float): Boolean {
        if (range <= 0) return false
        // Kept in bounds at every step: past an end, turning round changes the level at once.
        level = (level - dy / range).coerceIn(0f, 1f)
        val before = percent
        percent = (level * 100).roundToInt()
        return percent != before
    }
}

/**
 * Calls [onStart] for every swipe up or down of a single finger or pen, with where it was put down, and what that
 * answers for its moves (in px, down is positive); then [onEnd], also when the swipe is broken off.
 */
private suspend fun PointerInputScope.detectVerticalSwipes(onEnd: () -> Unit, onStart: (Offset) -> (Float) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    if (down.type != PointerType.Touch && down.type != PointerType.Stylus) return@awaitEachGesture
    val first = awaitVerticalStart(down) ?: return@awaitEachGesture
    val onMove = onStart(down.position)
    try {
        val moved = first.position.y - down.position.y
        // What went into telling the swipe from a tap doesn't count, so the level doesn't jump.
        onMove(moved - moved.sign * minOf(abs(moved), viewConfiguration.touchSlop))
        var y = first.position.y
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed || change.isConsumed) break
            change.consume()
            onMove(change.position.y - y)
            y = change.position.y
        }
    } finally {
        onEnd()
    }
}

/** The move that makes a swipe up or down of the touch, or null when it is something else: a tap, a drag to the side, two fingers. */
private suspend fun AwaitPointerEventScope.awaitVerticalStart(down: PointerInputChange): PointerInputChange? {
    while (true) {
        val change = awaitPointerEvent().changes.singleOrNull() ?: return null
        if (change.id != down.id || !change.pressed || change.isConsumed) return null
        val moved = change.position - down.position
        if (moved.getDistance() <= viewConfiguration.touchSlop) continue
        if (abs(moved.y) <= abs(moved.x)) return null
        change.consume()
        return change
    }
}

private data class ShownLevel(val brightness: Boolean, val level: Float)

@Composable
private fun LevelIndicator(shown: ShownLevel, muted: Boolean, modifier: Modifier = Modifier) {
    val percent = (shown.level * 100).roundToInt()
    Box(
        modifier.width(52.dp).heightIn(max = 188.dp).fillMaxHeight().clip(CircleShape).background(EMPTY).clearAndSetSemantics {
            testTag = "player.level"
            contentDescription = "${if (shown.brightness) "Brightness" else "Volume"} $percent%"
        },
    ) {
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(shown.level.coerceIn(0f, 1f)).background(JfColors.Accent))
        Icon(
            levelIcon(shown.brightness, percent, muted), contentDescription = null, tint = Color.White,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp).size(24.dp),
        )
    }
}

/** The icon for a level of [percent]; [muted] is the sound's only. */
internal fun levelIcon(brightness: Boolean, percent: Int, muted: Boolean): ImageVector = when {
    brightness -> when {
        percent <= 33 -> AppIcons.BrightnessLow
        percent <= 66 -> AppIcons.BrightnessMedium
        else -> AppIcons.BrightnessHigh
    }
    muted || percent == 0 -> AppIcons.VolumeOff
    percent <= 50 -> AppIcons.VolumeDown
    else -> AppIcons.VolumeUp
}

/** The part of the indicator above the level: grey, to be seen on the black beside a picture too. */
private val EMPTY = Color(0xCC3A3A3A)
private val MIN_EDGE = 24.dp
private const val INDICATOR_LINGERS_MS = 700L

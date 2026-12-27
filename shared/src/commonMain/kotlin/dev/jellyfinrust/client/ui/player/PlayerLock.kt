package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.navigation.SystemBackHandler
import dev.jellyfinrust.client.ui.theme.AppIcons
import kotlinx.coroutines.delay

/** One lock of the player, from the lock button to the unlock button: whether the unlock button is shown. */
internal class PlayerLock {
    var unlockShown by mutableStateOf(false)

    /** Counted, as a tap while the button is shown changes nothing else, and it must stay longer. */
    var asked by mutableStateOf(0)
        private set

    fun showUnlock() {
        unlockShown = true
        asked++
    }

    /**
     * The player's keys only show the unlock button, and Enter then presses it. Answers whether the key is taken: the others (the volume
     * buttons) are not the player's. Enter counts when it is let go, so that holding it down is one press.
     */
    fun onKey(event: KeyEvent, onUnlock: () -> Unit): Boolean {
        if (event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.DirectionCenter) {
            if (event.type == KeyEventType.KeyUp) if (unlockShown) onUnlock() else showUnlock()
            return true
        }
        // Whatever Shift is: N and P without it do nothing in an unlocked player, but they are its keys.
        if (playerKeyAction(event.key, isFullscreen = false, shift = true) == null) return false
        if (event.type == KeyEventType.KeyDown) showUnlock()
        return true
    }
}

/** Locks the player. For the end of the title bar: the bar below has no room for it on a small phone, and swipes begin on the picture. */
@Composable
internal fun LockButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("player.lock")) {
        Icon(Icons.Filled.Lock, contentDescription = "Lock the player", tint = Color.White)
    }
}

/**
 * Covers a locked player and takes every touch and the system's Back. A tap shows the unlock button, where the lock button
 * was in the title bar, for a moment; a tap on it unlocks. It stays when playback has [ended], as nothing is left to protect.
 *
 * For screen readers the unlock button is there all the time, also while it can't be seen: their users can't tap the picture to bring it up.
 */
@Composable
internal fun PlayerLockLayer(
    lock: PlayerLock,
    ended: Boolean,
    onUnlock: () -> Unit,
    backHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { enabled, onBack -> SystemBackHandler(enabled, onBack) },
) {
    val currentOnUnlock by rememberUpdatedState(onUnlock)
    // Longer for those who told the system that they need more time.
    val shownFor = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(UNLOCK_SHOWN_MS, containsIcons = true, containsControls = true) ?: UNLOCK_SHOWN_MS
    LaunchedEffect(lock, lock.asked, ended) {
        if (ended) {
            // Not between two episodes, where the end lasts only until the next one is asked for.
            delay(ENDED_FOR_GOOD_MS)
            lock.unlockShown = true
        } else {
            delay(shownFor)
            lock.unlockShown = false
        }
    }
    // Inside the app's own handler, so this one is asked first.
    backHandler(true) { }
    Box(
        // No semantics on this full-size node (see PlayerContent).
        Modifier.fillMaxSize()
            .pointerHoverIcon(if (lock.unlockShown) PointerIcon.Default else hiddenPointerIcon())
            .pointerInput(lock) { detectTaps { { lock.showUnlock() } } },
    ) {
        val shown = lock.unlockShown
        Box(
            Modifier.align(Alignment.TopEnd).padding(8.dp).size(48.dp)
                .pointerInput(lock) {
                    detectTaps {
                        // Whether it could be seen when the finger came down: it may come or go before the finger is lifted.
                        val seen = lock.unlockShown
                        return@detectTaps { if (seen) currentOnUnlock() else lock.showUnlock() }
                    }
                }
                .then(if (shown) Modifier.background(LOCK_BACKGROUND, CircleShape) else Modifier)
                .testTag("player.unlock")
                .semantics {
                    role = Role.Button
                    contentDescription = "Unlock the player"
                    onClick {
                        currentOnUnlock()
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (shown) Icon(AppIcons.LockOpen, contentDescription = null, tint = Color.White)
        }
    }
}

/**
 * Calls [onDown] for every finger or click that comes down, and what that answers if it is a tap: unlike `detectTapGestures`, not
 * for a swipe, and also while another finger rests on the picture (the thumb of the hand that holds the phone).
 */
private suspend fun PointerInputScope.detectTaps(onDown: () -> () -> Unit) = awaitPointerEventScope {
    val down = mutableMapOf<PointerId, Pair<Offset, () -> Unit>>()
    while (true) {
        for (change in awaitPointerEvent().changes) {
            if (change.changedToDown()) {
                change.consume()
                down[change.id] = change.position to onDown()
                continue
            }
            val (start, onTap) = down[change.id] ?: continue
            // Consumed: the system took the touch over.
            val tap = !change.isConsumed && (change.position - start).getDistance() <= viewConfiguration.touchSlop
            if (tap && change.pressed) continue
            down.remove(change.id)
            if (tap) onTap()
        }
    }
}

private val LOCK_BACKGROUND = Color.Black.copy(alpha = 0.6f)
private const val UNLOCK_SHOWN_MS = 3_000L
private const val ENDED_FOR_GOOD_MS = 500L

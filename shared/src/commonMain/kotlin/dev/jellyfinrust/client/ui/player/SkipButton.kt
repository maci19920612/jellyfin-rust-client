package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.theme.AppIcons

/** Tells the player around the skip button which touches and clicks are the button's: they don't show the controls. */
internal class SkipTouches {
    private var seen = false

    fun saw() {
        seen = true
    }

    /** Whether the event under way is the button's. Asked once for each, after the button has seen it. */
    fun take(): Boolean = seen.also { seen = false }
}

/**
 * The button that skips what plays ([SkipPrompt.label]), or for a moment that it was skipped with a button to undo it; nothing without a [prompt].
 * The place of the label is always there and is a live region: screen readers announce what appears in one, not one that appears.
 */
@Composable
internal fun SkipButton(prompt: SkipPrompt?, touches: SkipTouches, onSkip: () -> Unit, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        if (prompt == null) modifier else modifier.padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val look = when {
            prompt == null -> Modifier
            prompt.done -> Modifier.clip(SHAPE).background(BACKGROUND)
            else -> Modifier.pressable(touches, onSkip)
        }
        Box(
            // Merged only while there is a label: empty, it must be no stop for a screen reader.
            Modifier.weight(1f, fill = false).then(look)
                .semantics(mergeDescendants = prompt != null) { liveRegion = LiveRegionMode.Polite }.testTag("player.skip"),
        ) {
            if (prompt != null) Label(prompt.label, icon = !prompt.done)
        }
        if (prompt?.done == true) Box(Modifier.pressable(touches, onUndo).testTag("player.skip.undo")) { Label("Undo", icon = false) }
    }
}

@Composable
private fun Label(text: String, icon: Boolean) {
    Row(
        Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text, color = Color.White, style = MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).testTag("player.skip.label"),
        )
        if (icon) Icon(AppIcons.SkipNext, contentDescription = null, tint = Color.White)
    }
}

/** The look and the press of a button over the picture; the border says where the focus is. */
@Composable
private fun Modifier.pressable(touches: SkipTouches, onClick: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    return skipTouches(touches)
        .onFocusChanged { focused = it.isFocused }
        .clip(SHAPE)
        .background(BACKGROUND)
        .border(if (focused) 3.dp else 1.dp, Color.White.copy(alpha = if (focused) 1f else 0.6f), SHAPE)
        .clickable(role = Role.Button, onClick = onClick)
}

/** Notes the touches and clicks that begin here, and keeps those that move from being a press: a swipe that starts here doesn't skip. */
private fun Modifier.skipTouches(touches: SkipTouches): Modifier = pointerInput(touches) {
    val down = mutableMapOf<PointerId, Offset>()
    awaitPointerEventScope {
        while (true) {
            // Before the button, which is inside, and the player, which is around it and acts after both.
            for (change in awaitPointerEvent(PointerEventPass.Initial).changes) {
                if (change.changedToDown()) down[change.id] = change.position
                val start = down[change.id] ?: continue // the mouse only passes over it
                touches.saw()
                // Once is enough: the button gives a press up when a part of it was taken.
                if ((change.position - start).getDistance() > viewConfiguration.touchSlop) change.consume()
                if (!change.pressed) down.remove(change.id)
            }
        }
    }
}

private val SHAPE = RoundedCornerShape(8.dp)
private val BACKGROUND = Color.Black.copy(alpha = 0.7f)

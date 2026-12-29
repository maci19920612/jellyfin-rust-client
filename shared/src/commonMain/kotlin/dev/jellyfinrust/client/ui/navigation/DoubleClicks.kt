package dev.jellyfinrust.client.ui.navigation

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Around the screens of [navigator]: keeps a press from a settings screen that a double click on the row for it opened.
 * The screen comes up at the first click, so the second would land on whatever is there now and change a setting unseen.
 * Only presses that follow the last one as fast as a double click's, and began on another screen, are kept from it: a
 * later click counts at once, and the keyboard and screen readers don't come through here.
 */
fun Modifier.dropDoubleClicksIntoSettings(navigator: Navigator): Modifier = pointerInput(navigator) {
    awaitPointerEventScope {
        var pressedOn = navigator.current // the screen that the last press, or the first of a burst, was on
        var releasedAt: Long? = null
        while (true) {
            // Before the screen's own buttons see it.
            for (change in awaitPointerEvent(PointerEventPass.Initial).changes) {
                if (change.changedToDownIgnoreConsumed()) {
                    val soon = releasedAt?.let { change.uptimeMillis - it < viewConfiguration.doubleTapTimeoutMillis } == true
                    if (soon && navigator.current !== pressedOn && navigator.current.route is Route.SettingDetails) {
                        change.consume()
                    } else {
                        pressedOn = navigator.current
                    }
                } else if (change.changedToUpIgnoreConsumed()) {
                    releasedAt = change.uptimeMillis
                }
            }
        }
    }
}

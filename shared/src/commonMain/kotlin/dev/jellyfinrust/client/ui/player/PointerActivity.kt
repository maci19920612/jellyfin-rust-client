package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType

/**
 * Tells the user's mouse activity from the hover events Compose sends by itself when the layout
 * under a resting pointer changes (as when the controls hide). Presses, scrolls, and moves to a new
 * position count; enter, exit, release and moves that go nowhere only record where the pointer is.
 */
class PointerActivity {
    private var last: Offset? = null

    fun isActivity(type: PointerEventType, position: Offset): Boolean {
        val previous = last
        last = position
        return when (type) {
            PointerEventType.Press, PointerEventType.Scroll -> true
            PointerEventType.Move -> previous != null && previous != position
            else -> false
        }
    }
}

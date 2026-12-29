package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType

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

/**
 * Tells when fingers and pens show hidden controls, where they may also swipe the brightness or the volume ([LevelSwipes]):
 * such a swipe leaves the controls hidden, so a touch counts only once it is something else. [slop] is how far a finger
 * moves before it is known what it does.
 */
internal class TouchActivity(private val slop: Float) {
    /** Where each finger was first seen, while it isn't known yet what the touch is. */
    private val starts = mutableMapOf<PointerId, Offset>()
    private var undecided = false

    /** There was a swipe: nothing counts until every finger is up, also not one that rested meanwhile. */
    private var swiped = false

    /** Whether [event] is activity, or null when that is not for this to say (a mouse, or a touch that is no swipe). [swiping]: such a swipe is under way. */
    fun isActivity(event: PointerEvent, swiping: Boolean, mayBeSwipe: Boolean): Boolean? {
        if (event.changes.none { it.type == PointerType.Touch || it.type == PointerType.Stylus }) return null
        val lifted = event.changes.none { it.pressed }
        val press = event.type == PointerEventType.Press
        if (press && event.changes.count { it.pressed } == 1) {
            swiped = false
            undecided = false
        }
        if (swiping) swiped = true
        if (swiped) {
            undecided = false
            if (lifted) swiped = false
            return false
        }
        if (press && mayBeSwipe && !undecided) {
            undecided = true
            starts.clear()
        }
        if (!undecided) return null
        val other = lifted || event.changes.any { (it.position - starts.getOrPut(it.id) { it.position }).getDistance() > slop }
        if (other) undecided = false
        return other
    }
}

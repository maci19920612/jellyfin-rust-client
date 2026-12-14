package dev.jellyfinrust.client.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals

class PreviewPlacementTest {
    @Test
    fun pointerPositionsMapLikeTheSlidersTrack() {
        // The thumb's centre runs from 7 px into the bar to 7 px before its end.
        assertEquals(0f, seekFraction(7f, 514f, 7f))
        assertEquals(0.5f, seekFraction(257f, 514f, 7f))
        assertEquals(1f, seekFraction(600f, 514f, 7f))
        assertEquals(0f, seekFraction(3f, 10f, 7f))
    }

    @Test
    fun thePreviewIsCentredOverTheThumbAndKeptInsideTheWindow() {
        // Bar at 50 px in a 700 px window, 514 wide, preview 100 wide.
        assertEquals(257f - 50f, previewLeft(0.5f, 50f, 514f, 7f, 100f, 700f), 0.01f)
        // At the start: the preview's left edge stops at the window's edge (0 in the window, -50 from the bar).
        assertEquals(-50f, previewLeft(0f, 50f, 514f, 7f, 200f, 700f))
        // At the end: its right edge stops at the window's.
        assertEquals(600f - 200f - 50f, previewLeft(1f, 50f, 514f, 7f, 200f, 600f))
    }
}

class HoverFractionTest {
    private fun hover(type: androidx.compose.ui.input.pointer.PointerEventType, pointer: androidx.compose.ui.input.pointer.PointerType, x: Float = 257f, y: Float = 10f) =
        hoverFraction(type, pointer, x, y, 514f, 20f, 7f)

    @Test
    fun aMouseHoversWhereItIsOverTheBar() {
        val mouse = androidx.compose.ui.input.pointer.PointerType.Mouse
        assertEquals(0.5f, hover(androidx.compose.ui.input.pointer.PointerEventType.Move, mouse))
        assertEquals(0.5f, hover(androidx.compose.ui.input.pointer.PointerEventType.Release, mouse)) // still over the bar, and a mouse keeps hovering
        assertEquals(null, hover(androidx.compose.ui.input.pointer.PointerEventType.Exit, mouse))
        assertEquals(null, hover(androidx.compose.ui.input.pointer.PointerEventType.Move, mouse, y = -150f))
        assertEquals(null, hover(androidx.compose.ui.input.pointer.PointerEventType.Release, mouse, x = 600f))
    }

    @Test
    fun aPenThatLiftsIsNoLongerHoveringEvenOverTheBar() {
        val pen = androidx.compose.ui.input.pointer.PointerType.Stylus
        assertEquals(0.5f, hover(androidx.compose.ui.input.pointer.PointerEventType.Move, pen)) // a pen that hovers
        assertEquals(null, hover(androidx.compose.ui.input.pointer.PointerEventType.Release, pen)) // no Exit follows for one that doesn't
        assertEquals(null, hover(androidx.compose.ui.input.pointer.PointerEventType.Exit, pen))
    }
}

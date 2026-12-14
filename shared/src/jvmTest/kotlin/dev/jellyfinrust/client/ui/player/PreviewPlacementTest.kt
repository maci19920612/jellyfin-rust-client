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

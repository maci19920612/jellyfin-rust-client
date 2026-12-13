package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PointerActivityTest {
    private val pointer = PointerActivity()

    @Test
    fun aMoveWithoutMovementIsNotActivity() {
        pointer.isActivity(PointerEventType.Move, Offset(100f, 100f))
        // What Compose sends when the controls hide under a still pointer.
        assertFalse(pointer.isActivity(PointerEventType.Move, Offset(100f, 100f)))
        assertFalse(pointer.isActivity(PointerEventType.Enter, Offset(100f, 100f)))
    }

    @Test
    fun movingIsActivity() {
        pointer.isActivity(PointerEventType.Enter, Offset(100f, 100f))
        assertTrue(pointer.isActivity(PointerEventType.Move, Offset(101f, 100f)))
        assertTrue(pointer.isActivity(PointerEventType.Move, Offset(101f, 140f)))
    }

    @Test
    fun theFirstEventOnlyRecordsWhereThePointerIs() {
        // The player opened under a resting pointer.
        assertFalse(pointer.isActivity(PointerEventType.Move, Offset(5f, 5f)))
    }

    @Test
    fun pressesAndScrollsAreActivity() {
        assertTrue(pointer.isActivity(PointerEventType.Press, Offset(5f, 5f)))
        assertFalse(pointer.isActivity(PointerEventType.Release, Offset(5f, 5f)))
        assertTrue(pointer.isActivity(PointerEventType.Scroll, Offset(5f, 5f)))
    }

    @Test
    fun enterAndExitAreNotActivity() {
        assertFalse(pointer.isActivity(PointerEventType.Exit, Offset(-1f, 5f)))
        assertFalse(pointer.isActivity(PointerEventType.Enter, Offset(3f, 5f)))
    }
}

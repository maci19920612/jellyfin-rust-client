package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.input.pointer.PointerIcon
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import java.awt.GraphicsEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PlayerCursorTest {
    private val playing = PlayerUi(player = PlayerState(status = PlayerStatus.Playing))

    @Test
    fun hiddenWithTheControls() {
        assertEquals(hiddenPointerIcon(), playerPointerIcon(playing.copy(controlsVisible = false)))
        if (!GraphicsEnvironment.isHeadless()) assertNotEquals(PointerIcon.Default, hiddenPointerIcon())
    }

    @Test
    fun shownWithTheControlsOrAnError() {
        assertEquals(PointerIcon.Default, playerPointerIcon(playing))
        assertEquals(PointerIcon.Default, playerPointerIcon(playing.copy(controlsVisible = false, error = "Couldn't play this file.")))
    }

    @Test
    fun testsRunWithoutStealingMacOsFocus() {
        assertEquals("true", System.getProperty("apple.awt.UIElement"))
    }
}

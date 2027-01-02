package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerKeysTest {
    @Test
    fun everyMapping() {
        for (fullscreen in listOf(false, true)) {
            assertEquals(PlayerAction.TogglePause, playerKeyAction(Key.Spacebar, fullscreen))
            assertEquals(PlayerAction.SeekBy(-10_000), playerKeyAction(Key.DirectionLeft, fullscreen))
            assertEquals(PlayerAction.SeekBy(10_000), playerKeyAction(Key.DirectionRight, fullscreen))
            assertEquals(PlayerAction.VolumeBy(5), playerKeyAction(Key.DirectionUp, fullscreen))
            assertEquals(PlayerAction.VolumeBy(-5), playerKeyAction(Key.DirectionDown, fullscreen))
            assertEquals(PlayerAction.ToggleFullscreen, playerKeyAction(Key.F, fullscreen))
            assertEquals(PlayerAction.SkipSegment, playerKeyAction(Key.S, fullscreen))
        }
    }

    @Test
    fun escapeLeavesFullscreenFirst() {
        assertEquals(PlayerAction.ExitFullscreen, playerKeyAction(Key.Escape, isFullscreen = true))
        assertEquals(PlayerAction.Close, playerKeyAction(Key.Escape, isFullscreen = false))
    }

    @Test
    fun shiftNAndShiftPChangeEpisode() {
        assertEquals(PlayerAction.NextEpisode, playerKeyAction(Key.N, false, shift = true))
        assertEquals(PlayerAction.PreviousEpisode, playerKeyAction(Key.P, false, shift = true))
        assertNull(playerKeyAction(Key.N, false))
        assertNull(playerKeyAction(Key.P, false))
    }

    @Test
    fun otherKeysDoNothing() {
        assertNull(playerKeyAction(Key.A, false))
        assertNull(playerKeyAction(Key.Enter, false))
    }
}

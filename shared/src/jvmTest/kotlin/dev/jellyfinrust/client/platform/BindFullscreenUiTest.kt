package dev.jellyfinrust.client.platform

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class BindFullscreenUiTest {
    @Test
    fun windowFollowsTheControllerAndRestoresItsPlacement() = runComposeUiTest {
        val window = WindowState(placement = WindowPlacement.Maximized)
        val controller = FullscreenState()
        setContent { BindFullscreen(window, controller) }
        waitForIdle()
        controller.setFullscreen(true)
        waitForIdle()
        assertEquals(WindowPlacement.Fullscreen, window.placement)
        controller.setFullscreen(false)
        waitForIdle()
        assertEquals(WindowPlacement.Maximized, window.placement)
    }

    @Test
    fun leavingFullscreenTheUserEnteredRestoresTheirPlacement() = runComposeUiTest {
        val window = WindowState(placement = WindowPlacement.Maximized)
        val controller = FullscreenState()
        setContent { BindFullscreen(window, controller) }
        waitForIdle()
        window.placement = WindowPlacement.Fullscreen // the macOS green button
        waitForIdle()
        controller.setFullscreen(false) // Esc in the player
        waitForIdle()
        assertEquals(WindowPlacement.Maximized, window.placement)
    }

    @Test
    fun userChangesReachTheController() = runComposeUiTest {
        val window = WindowState()
        val controller = FullscreenState()
        setContent { BindFullscreen(window, controller) }
        waitForIdle()
        window.placement = WindowPlacement.Fullscreen // the macOS green button
        waitForIdle()
        assertTrue(controller.isFullscreen.value)
        window.placement = WindowPlacement.Floating
        waitForIdle()
        assertFalse(controller.isFullscreen.value)
    }
}

package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState

/**
 * Makes the window follow [controller], restoring the last placement it had outside fullscreen
 * (for example maximized), and reports fullscreen changes the user makes outside the app (the
 * macOS green button) back to it.
 */
@Composable
fun BindFullscreen(windowState: WindowState, controller: WindowController) {
    val fullscreen by controller.isFullscreen.collectAsState()
    var restore by remember { mutableStateOf(WindowPlacement.Floating) }
    LaunchedEffect(fullscreen) {
        val isFullscreen = windowState.placement == WindowPlacement.Fullscreen
        if (fullscreen && !isFullscreen) {
            windowState.placement = WindowPlacement.Fullscreen
        } else if (!fullscreen && isFullscreen) {
            windowState.placement = restore
        }
    }
    LaunchedEffect(windowState, controller) {
        snapshotFlow { windowState.placement }.collect {
            if (it != WindowPlacement.Fullscreen) restore = it // also when the user changes it
            controller.setFullscreen(it == WindowPlacement.Fullscreen)
        }
    }
}

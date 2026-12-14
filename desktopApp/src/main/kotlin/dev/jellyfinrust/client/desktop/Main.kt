package dev.jellyfinrust.client.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.Startup
import dev.jellyfinrust.client.pendingWorkShutdownHook
import dev.jellyfinrust.client.platform.BindFullscreen
import dev.jellyfinrust.client.platform.DesktopPlatformServices
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.awt.Desktop
import java.awt.desktop.QuitStrategy

fun main() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    when (val startup = runBlocking { AppGraph.startOrFail({ DesktopPlatformServices() }, appScope) }) {
        is Startup.Failed -> application {
            Window(onCloseRequest = ::exitApplication, title = AppInfo.NAME) {
                StartupErrorScreen(startup.dataFolder, startup.reason)
            }
        }
        is Startup.Ready -> {
            Runtime.getRuntime().addShutdownHook(pendingWorkShutdownHook(startup.graph))
            // Cmd+Q closes the window like its close button does, instead of exiting at once.
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_STRATEGY)) {
                Desktop.getDesktop().setQuitStrategy(QuitStrategy.CLOSE_ALL_WINDOWS)
            }
            application {
                val windowState = rememberWindowState(width = 1280.dp, height = 800.dp)
                var windowOpen by remember { mutableStateOf(true) }
                // The player's sleep timer quits the app as closing the window does.
                DisposableEffect(Unit) {
                    val desktop = startup.graph.platform as? DesktopPlatformServices
                    desktop?.exitHandler = { windowOpen = false }
                    onDispose { desktop?.exitHandler = null }
                }
                if (windowOpen) {
                    Window(onCloseRequest = { windowOpen = false }, title = AppInfo.NAME, state = windowState) {
                        BindFullscreen(windowState, startup.graph.platform.windowController)
                        App(startup.graph)
                    }
                } else {
                    // The window and its screens have left the composition, so nothing can create a screen
                    // model again. End playback (its stop report is pending work the shutdown hook waits for).
                    LaunchedEffect(Unit) {
                        startup.graph.navigator.disposeAll()
                        exitApplication()
                    }
                }
            }
        }
    }
}

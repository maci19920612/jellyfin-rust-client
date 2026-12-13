package dev.jellyfinrust.client.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.platform.DesktopPlatformServices
import dev.jellyfinrust.client.ui.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

fun main() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val graph = runBlocking { AppGraph.create(DesktopPlatformServices(), appScope).also { it.start() } }
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = AppInfo.NAME,
            state = rememberWindowState(width = 1280.dp, height = 800.dp),
        ) {
            App(graph)
        }
    }
}

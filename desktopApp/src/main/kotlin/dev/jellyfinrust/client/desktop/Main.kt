package dev.jellyfinrust.client.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.platform.DesktopPlatformServices
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

fun main() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val platform = DesktopPlatformServices()
    val graph = try {
        runBlocking { AppGraph.create(platform, appScope).also { it.start() } }
    } catch (e: Exception) {
        e.printStackTrace()
        application {
            Window(onCloseRequest = ::exitApplication, title = AppInfo.NAME) {
                StartupErrorScreen(platform.dirs.root.toString(), e.message ?: e.toString())
            }
        }
        return
    }
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = AppInfo.NAME,
            state = rememberWindowState(width = 1280.dp, height = 800.dp),
        ) {
            App(graph)
        }
    }
    // Let a sign-out reach the server before the JVM exits.
    runBlocking { graph.finishPendingWork(timeoutMs = 5_000) }
}

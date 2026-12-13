package dev.jellyfinrust.client

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.ComposeUIViewController
import dev.jellyfinrust.client.platform.IosPlatformServices
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import platform.UIKit.UIViewController

private val appScope = MainScope()

/** The one AppGraph of the process, shared by every scene and view controller. */
private val graph = appScope.async(start = CoroutineStart.LAZY) {
    AppGraph.create(IosPlatformServices(), appScope).also { it.start() }
}

@Suppress("FunctionName", "unused") // Called from Swift.
fun MainViewController(): UIViewController = ComposeUIViewController {
    var ready by remember { mutableStateOf<AppGraph?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            ready = graph.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message ?: e.toString()
        }
    }
    failure?.let { StartupErrorScreen(IosPlatformServices().dirs.root.toString(), it) }
    ready?.let { App(it) }
}

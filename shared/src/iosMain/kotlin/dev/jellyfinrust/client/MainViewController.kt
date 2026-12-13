package dev.jellyfinrust.client

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.ComposeUIViewController
import dev.jellyfinrust.client.platform.IosPlatformServices
import dev.jellyfinrust.client.ui.App
import kotlinx.coroutines.MainScope
import platform.UIKit.UIViewController

private val appScope = MainScope()

@Suppress("FunctionName", "unused") // Called from Swift.
fun MainViewController(): UIViewController = ComposeUIViewController {
    var graph by remember { mutableStateOf<AppGraph?>(null) }
    LaunchedEffect(Unit) { graph = AppGraph.create(IosPlatformServices(), appScope).also { it.start() } }
    graph?.let { App(it) }
}

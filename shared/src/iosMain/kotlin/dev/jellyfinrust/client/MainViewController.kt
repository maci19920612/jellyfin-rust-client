package dev.jellyfinrust.client

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import dev.jellyfinrust.client.download.DownloadEvents
import dev.jellyfinrust.client.platform.IosAppState
import dev.jellyfinrust.client.platform.IosPlatformServices
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UIKit.UIViewController

private val appScope = MainScope()

/** The one AppGraph of the process, shared by every scene and view controller. */
private val startup = appScope.async(start = CoroutineStart.LAZY) {
    AppGraph.startOrFail({ IosPlatformServices() }, appScope)
}

/**
 * iOS has downloads to tell of, and has started the app for that or woken it up, maybe without any screen: the
 * queue is made here then, and goes on by itself. [completion] is called when the app may be suspended again.
 */
@Suppress("unused") // Called from Swift.
fun handleDownloadEvents(completion: () -> Unit) {
    if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground) IosAppState.startedInBackground()
    DownloadEvents.arrived(completion)
    startup.start()
}

@Suppress("FunctionName", "unused") // Called from Swift.
// The app pads for the keyboard itself (WindowInsets.safeDrawing); the controller must not pan as well.
fun MainViewController(): UIViewController = ComposeUIViewController(configure = { onFocusBehavior = OnFocusBehavior.DoNothing }) {
    var result by remember { mutableStateOf<Startup?>(null) }
    LaunchedEffect(Unit) { result = startup.await() }
    when (val s = result) {
        is Startup.Ready -> App(s.graph)
        is Startup.Failed -> StartupErrorScreen(s.dataFolder, s.reason)
        null -> Unit
    }
}

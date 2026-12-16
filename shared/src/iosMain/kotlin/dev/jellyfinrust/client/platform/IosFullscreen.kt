package dev.jellyfinrust.client.platform

import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/** The player's fullscreen on iOS; one for the process, as the app has one window. */
internal object IosFullscreen : WindowController by FullscreenState()

/** Calls [onChange] on the main thread with the current state and every change, for as long as the app runs. */
@Suppress("unused") // Called from Swift.
fun observeFullscreen(onChange: (Boolean) -> Unit) {
    MainScope().launch { IosFullscreen.isFullscreen.collect { onChange(it) } }
}

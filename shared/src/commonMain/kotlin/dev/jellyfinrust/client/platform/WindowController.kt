package dev.jellyfinrust.client.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The app window's fullscreen state, where the platform has one. */
interface WindowController {
    val isFullscreen: StateFlow<Boolean>
    fun setFullscreen(fullscreen: Boolean)
}

/** Holds the requested state; the desktop window follows it, and reports changes the user makes (see Main.kt). */
class FullscreenState : WindowController {
    private val current = MutableStateFlow(false)
    override val isFullscreen: StateFlow<Boolean> = current.asStateFlow()

    override fun setFullscreen(fullscreen: Boolean) {
        current.value = fullscreen
    }
}

/** For platforms without a window to make fullscreen. */
object NoWindowController : WindowController {
    override val isFullscreen: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
    override fun setFullscreen(fullscreen: Boolean) = Unit
}

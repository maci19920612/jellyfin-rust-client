package dev.jellyfinrust.client.platform

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Fullscreen on Android: the status and navigation bars hide while [controller] asks for it, and
 * a swipe from the edge shows them for a moment, as video apps do. Leaving the screen shows them.
 */
@Composable
fun BindSystemBars(window: Window, controller: WindowController) {
    val fullscreen by controller.isFullscreen.collectAsState()
    DisposableEffect(window, fullscreen) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        if (fullscreen) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/**
 * Turns [activity] to landscape while [controller] says fullscreen: either way up as the phone is held, also with the
 * system's auto-rotate off. Outside fullscreen every orientation is allowed. The activity handles the change itself
 * (configChanges in the manifest), so playback goes on.
 *
 * The system doesn't turn the screen for it in split screen and, from Android 16, on large screens (a smallest width of
 * 600 dp or more): the picture is then fitted into the window as it is (which some versions make landscape, with bars).
 * A large screen remembers the request for when it gets smaller (a foldable is folded), but ignores a change back to
 * UNSPECIFIED, which would keep the app in landscape after that: so USER, which allows the same orientations.
 *
 * Asked for outside fullscreen too, not only on leaving it: the system also remembers the request of an app whose process
 * it ended in the background, and opens it again in landscape.
 */
@Composable
fun BindOrientation(activity: Activity, controller: WindowController) {
    val fullscreen by controller.isFullscreen.collectAsState()
    LaunchedEffect(activity, fullscreen) {
        activity.requestedOrientation =
            if (fullscreen) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_USER
    }
}

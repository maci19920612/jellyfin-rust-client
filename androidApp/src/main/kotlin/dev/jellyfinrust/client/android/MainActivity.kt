package dev.jellyfinrust.client.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import dev.jellyfinrust.client.Startup
import dev.jellyfinrust.client.platform.AndroidPlatformServices
import dev.jellyfinrust.client.platform.BindOrientation
import dev.jellyfinrust.client.platform.BindSystemBars
import dev.jellyfinrust.client.platform.MutablePlaybackHost
import dev.jellyfinrust.client.platform.PIP_PLAY_PAUSE
import dev.jellyfinrust.client.platform.PipPlayerState
import dev.jellyfinrust.client.platform.PipWindow
import dev.jellyfinrust.client.platform.pipParams
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen

class MainActivity : ComponentActivity() {
    /** Once the app has started. */
    private var playbackHost: MutablePlaybackHost? = null

    private var pipWindow: PipWindow? = null

    private val pipButton = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            playbackHost?.onPipPlayPause()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The app is always dark: light icons on both bars whatever the system theme. The semi-transparent
        // scrim behind them is drawn by the app (SystemBarScrims), so the same on every version; the
        // system's own navigation bar contrast scrim would come on top of it.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, pipButton, IntentFilter(PIP_PLAY_PAUSE), ContextCompat.RECEIVER_NOT_EXPORTED)
        val deferred = (application as JellyfinApplication).startup
        setContent {
            var startup by remember { mutableStateOf<Startup?>(null) }
            LaunchedEffect(Unit) { startup = deferred.await() }
            when (val s = startup) {
                is Startup.Ready -> {
                    BindSystemBars(window, s.graph.platform.windowController)
                    BindOrientation(this@MainActivity, s.graph.platform.windowController)
                    val android = s.graph.platform as? AndroidPlatformServices
                    val host = android?.playbackHost
                    DisposableEffect(s) {
                        android?.activity = this@MainActivity
                        playbackHost = host
                        val window = host?.let { PipWindow(it, lifecycleScope) }
                        pipWindow = window
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) window?.onStarted(isInPictureInPictureMode)
                        host?.enterPip = { if (!enterPip()) Toast.makeText(this@MainActivity, "Picture in picture is turned off for this app in the system's settings", Toast.LENGTH_LONG).show() }
                        host?.exitPip = { moveTaskToBack(false) } // the window goes, the app stays as it is
                        onDispose {
                            if (android?.activity === this@MainActivity) {
                                android.activity = null
                                host?.enterPip = null
                                host?.exitPip = null
                                window?.onDisposed(remade = isChangingConfigurations)
                            }
                        }
                    }
                    if (host != null && host.supportsPictureInPicture) {
                        LaunchedEffect(host) { host.pipState.collect { setPictureInPictureParams(pipParams(it)) } }
                    }
                    App(s.graph)
                }
                is Startup.Failed -> StartupErrorScreen(s.dataFolder, s.reason)
                null -> Unit
            }
        }
    }

    override fun onStart() {
        super.onStart()
        pipWindow?.onStarted(isInPictureInPictureMode)
    }

    override fun onDestroy() {
        unregisterReceiver(pipButton)
        super.onDestroy()
    }

    /** The user leaves the app. From Android 12 on the system opens the window by itself ([pipParams]), for the home gesture too. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && playbackHost?.pipState?.value?.autoEnterEnabled == true) enterPip()
    }

    /** Whether the window opens: the user may forbid it in the system's settings, and then the app is simply left. */
    private fun enterPip(): Boolean {
        val host = playbackHost ?: return true
        if (isInPictureInPictureMode) return true
        return try {
            enterPictureInPictureMode(pipParams(host.pipState.value))
        } catch (_: IllegalStateException) {
            false // the activity is on its way out, or the device doesn't allow it now
        }
    }

    private fun pipParams(state: PipPlayerState) = pipParams(this, state, playIcon = R.drawable.ic_pip_play, pauseIcon = R.drawable.ic_pip_pause)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipWindow?.onModeChanged(isInPictureInPictureMode, started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
}

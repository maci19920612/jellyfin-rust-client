package dev.jellyfinrust.client.android

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.jellyfinrust.client.Startup
import dev.jellyfinrust.client.platform.AndroidPlatformServices
import dev.jellyfinrust.client.platform.BindOrientation
import dev.jellyfinrust.client.platform.BindSystemBars
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen

class MainActivity : ComponentActivity() {
    private val localNetworkLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(), // tells a cancelled request (no result) from a refusal
    ) { results ->
        (application as JellyfinApplication).localNetworkAccess.onPermissionResult(this, results.values.firstOrNull())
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
        val app = application as JellyfinApplication
        app.localNetworkAccess.attach(this, localNetworkLauncher)
        val deferred = app.startup
        setContent {
            var startup by remember { mutableStateOf<Startup?>(null) }
            LaunchedEffect(Unit) { startup = deferred.await() }
            when (val s = startup) {
                is Startup.Ready -> {
                    BindSystemBars(window, s.graph.platform.windowController)
                    BindOrientation(this@MainActivity, s.graph.platform.windowController)
                    DisposableEffect(s) {
                        val android = s.graph.platform as? AndroidPlatformServices
                        android?.activity = this@MainActivity
                        onDispose { if (android?.activity === this@MainActivity) android.activity = null }
                    }
                    App(s.graph)
                }
                is Startup.Failed -> StartupErrorScreen(s.dataFolder, s.reason)
                null -> Unit
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as JellyfinApplication).localNetworkAccess.refresh()
    }

    override fun onDestroy() {
        (application as JellyfinApplication).localNetworkAccess.detach(this)
        super.onDestroy()
    }
}

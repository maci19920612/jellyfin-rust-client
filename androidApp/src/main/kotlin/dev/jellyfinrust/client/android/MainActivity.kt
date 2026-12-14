package dev.jellyfinrust.client.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.jellyfinrust.client.Startup
import dev.jellyfinrust.client.platform.AndroidPlatformServices
import dev.jellyfinrust.client.platform.BindSystemBars
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val deferred = (application as JellyfinApplication).startup
        setContent {
            var startup by remember { mutableStateOf<Startup?>(null) }
            LaunchedEffect(Unit) { startup = deferred.await() }
            when (val s = startup) {
                is Startup.Ready -> {
                    BindSystemBars(window, s.graph.platform.windowController)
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
}

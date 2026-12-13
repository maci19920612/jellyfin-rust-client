package dev.jellyfinrust.client.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.platform.AndroidPlatformServices
import dev.jellyfinrust.client.ui.App

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            var graph by remember { mutableStateOf<AppGraph?>(null) }
            LaunchedEffect(Unit) {
                graph = AppGraph.create(AndroidPlatformServices(applicationContext), lifecycleScope).also { it.start() }
            }
            graph?.let { App(it) }
        }
    }
}

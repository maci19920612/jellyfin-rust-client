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
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.ui.App
import dev.jellyfinrust.client.ui.StartupErrorScreen
import kotlinx.coroutines.CancellationException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val deferred = (application as JellyfinApplication).graph
        setContent {
            var graph by remember { mutableStateOf<AppGraph?>(null) }
            var failure by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                try {
                    graph = deferred.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e.message ?: e.toString()
                }
            }
            failure?.let { StartupErrorScreen(filesDir.absolutePath, it) }
            graph?.let { App(it) }
        }
    }
}

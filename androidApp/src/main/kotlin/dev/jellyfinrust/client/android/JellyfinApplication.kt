package dev.jellyfinrust.client.android

import android.app.Application
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.Startup
import dev.jellyfinrust.client.platform.AndroidPlatformServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** Holds the one AppGraph of the process, so activity re-creation (rotation) never builds another. */
class JellyfinApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val startup: Deferred<Startup> by lazy {
        appScope.async { AppGraph.startOrFail({ AndroidPlatformServices(this@JellyfinApplication) }, appScope) }
    }
}

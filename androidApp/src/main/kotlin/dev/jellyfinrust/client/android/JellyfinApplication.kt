package dev.jellyfinrust.client.android

import android.app.Application
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.Startup
import dev.jellyfinrust.client.platform.AndroidLocalNetworkAccess
import dev.jellyfinrust.client.platform.AndroidPlatformServices
import dev.jellyfinrust.client.platform.AppVisibility
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** Holds the one AppGraph of the process, so activity re-creation (rotation) never builds another. */
class JellyfinApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Created with the process so permission results survive activity recreation during a prompt. */
    lateinit var localNetworkAccess: AndroidLocalNetworkAccess
        private set

    /** Building the graph starts with the process, in parallel with the activity and its first frame, not after them. */
    override fun onCreate() {
        super.onCreate()
        visibility = AppVisibility(this) // here, on the main thread and before the first activity: it counts them from the start
        localNetworkAccess = AndroidLocalNetworkAccess(this)
        startup
    }

    private lateinit var visibility: AppVisibility

    val startup: Deferred<Startup> by lazy {
        appScope.async {
            AppGraph.startOrFail({ AndroidPlatformServices(this@JellyfinApplication, visibility, localNetworkAccess) }, appScope)
        }
    }
}

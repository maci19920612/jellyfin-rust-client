package dev.jellyfinrust.client.platform

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the app is on screen: one of its activities is started. An activity is stopped when the
 * app is left and when the screen goes off. One that Android makes again for a change of
 * configuration is stopped too, but the app stays on screen then (see [StartedActivities]).
 *
 * It is made in [Application.onCreate], before any activity exists, so it misses none; from then on
 * everything of it happens on the main thread. It is known whether or not a screen of the app is
 * being drawn, which a player needs: one made while the app is away has nobody to draw for.
 */
class AppVisibility(app: Application) {
    private val started = StartedActivities()
    private val listeners = mutableListOf<(Boolean) -> Unit>()

    val visible: Boolean get() = started.any

    private val current = MutableStateFlow(false)

    /** [visible], to be observed from any thread. */
    val state: StateFlow<Boolean> = current.asStateFlow()

    init {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (started.start()) tell()
            }

            override fun onActivityStopped(activity: Activity) {
                if (started.stop(toBeRemade = activity.isChangingConfigurations)) tell()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun tell() {
        current.value = visible
        listeners.toList().forEach { it(visible) }
    }

    /** Calls [listener] now and at every change, on the main thread (where this is called), until the answer is called. */
    fun observe(listener: (Boolean) -> Unit): () -> Unit {
        listeners += listener
        listener(visible)
        return { listeners -= listener }
    }
}

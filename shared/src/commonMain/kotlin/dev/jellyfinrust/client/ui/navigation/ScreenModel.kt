package dev.jellyfinrust.client.ui.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.coroutines.CoroutineContext

/** State and logic of one screen. Lives as long as its back-stack entry. */
abstract class ScreenModel(context: CoroutineContext = Dispatchers.Main) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + context)

    open fun dispose() {
        scope.cancel()
    }
}

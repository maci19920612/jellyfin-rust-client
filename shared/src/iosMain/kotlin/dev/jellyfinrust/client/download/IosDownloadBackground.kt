package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.platform.IosAppState
import dev.jellyfinrust.client.player.mpv.BackgroundTime
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter

/**
 * Downloads on iOS while the app is not on screen. The system fetches the files ([UrlSessionDownloads]);
 * what is left for the app between two of them (naming a file, its posters, the next one) needs [time] in
 * the background, which is asked for while there is such work. iOS has no notification that shows a
 * progress, so the user is told when a download ends.
 */
internal class IosDownloadBackground(
    /** Whether the queue only waits for the system ([SystemFileTransfer.waiting]). */
    waiting: StateFlow<Boolean>,
    private val time: BackgroundTime,
) : DownloadBackground {
    private val scope = MainScope()

    /** [show]'s last word; null until it has said one. */
    private class Shown(val status: DownloadStatus?)
    private val shown = MutableStateFlow<Shown?>(null)

    /** Whether the app has nothing to do: the system is fetching, or the queue is empty. */
    private val idle: Flow<Boolean> = combine(shown, waiting) { now, system -> now != null && (now.status == null || system) }.distinctUntilChanged()

    override fun attach(queue: BackgroundQueue) {
        scope.launch { idle.collect { if (it) time.end() else time.begin() } }
    }

    override fun show(status: DownloadStatus?) {
        shown.value = Shown(status)
    }

    /** iOS has told all it woke the app up for: once the queue has dealt with it, the app may be suspended again. */
    fun eventsTold() {
        scope.launch {
            withTimeoutOrNull(DownloadEvents.WORK_MS) { idle.first { it } }
            DownloadEvents.done()
        }
    }

    /** On screen, the app shows it itself. */
    override fun ended(download: DownloadEnded) {
        if (IosAppState.inForeground) return
        val content = UNMutableNotificationContent().apply {
            setTitle(download.headline)
            setBody(download.text)
            setThreadIdentifier("downloads") // the episodes of a show stay together
        }
        UNUserNotificationCenter.currentNotificationCenter()
            .addNotificationRequest(UNNotificationRequest.requestWithIdentifier(download.itemId, content, trigger = null), withCompletionHandler = null)
    }

    /** iOS asks the user the first time only. */
    override fun askToNotify() {
        UNUserNotificationCenter.currentNotificationCenter()
            .requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
    }
}

/** iOS wakes the app up, or starts it, when downloads have ended, and wants to hear when it is done with them. On the main thread. */
internal object DownloadEvents {
    /** iOS gives the app about half a minute. */
    const val WORK_MS = 20_000L

    private val scope = MainScope()
    private var completion: (() -> Unit)? = null

    fun arrived(completion: () -> Unit) {
        done()
        this.completion = completion
        scope.launch {
            delay(WORK_MS + 5_000) // whatever became of the queue (an app that couldn't start has none)
            if (DownloadEvents.completion === completion) done()
        }
    }

    fun done() {
        val call = completion ?: return
        completion = null
        call()
    }
}

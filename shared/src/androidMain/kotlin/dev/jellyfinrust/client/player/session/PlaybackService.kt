package dev.jellyfinrust.client.player.session

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.R
import dev.jellyfinrust.client.playback.ServiceStartArrival
import dev.jellyfinrust.client.playback.ServiceStop
import dev.jellyfinrust.client.playback.playbackServiceOwesNotification
import dev.jellyfinrust.client.playback.playbackServiceStartArrived
import dev.jellyfinrust.client.playback.playbackServiceStop

/**
 * Keeps the app playing while it is not on screen: a foreground service of type `mediaPlayback`,
 * which Media3 puts in the foreground while the session plays and whose notification (title,
 * picture, play/pause, seek bar) it draws. The session is [AndroidMediaControls]'s and outlives the
 * service: Android ends a service that sits in the background not playing, and another is started
 * when the session plays again. So a service that ends, by [finish] or by Android, lets go of the
 * session first: Media3 doesn't, and what it leaves attached would act for a dead service.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val main = Handler(Looper.getMainLooper())

    /** [finish] ran: Android destroys it a moment later, or when a start that is on its way to it has arrived (see [stop]). */
    private var finished = false

    /**
     * A start may have promised Android a notification that it hasn't seen yet: every start may, as
     * far as is known here, until the service is seen in the foreground or has shown one itself.
     */
    private var mayOwe = true
    private val promiseDue = Runnable { keepForegroundPromise() }

    /** The last start that arrived here; 0 before the first. */
    private var lastStartId = 0

    /** Android was told to stop the service, and took it: what arrives after that is nobody's. */
    private var stopped = false

    /** Ends the playback of a task that was removed, if that playback hasn't done so itself by then. */
    private var removedDue = Runnable {}

    override fun onCreate() {
        super.onCreate()
        setListener(object : Listener {
            // Android 12 and later: Media3 wanted the service in the foreground while the app was in the background too long.
            override fun onForegroundServiceStartNotAllowedException() {
                Log.w(TAG, "The playback service may not enter the foreground from the background; playback goes on without its notification")
            }
        })
        AndroidMediaControls.attach(this)
    }

    /**
     * Any start may be a foreground service's, which promises Android a notification within seconds:
     * the app's own from the background, and the play button of a notification that Media3 drew for
     * a paused or ended playback. Media3 keeps the promise as soon as it sees the session play. If
     * it doesn't (the play did nothing, or was paused again meanwhile), [keepForegroundPromise] does.
     *
     * Most starts are Media3's own, though: while the service is in the foreground it starts it again
     * as a foreground service for every update of its notification (`MediaNotificationManager.startForeground`),
     * and enters the foreground right after. Such a start arrives here with the service in the
     * foreground, and so may any other. Nothing is owed then, for this start or an earlier one: Android
     * asks nothing of a service that is in the foreground when it is started, and entering it keeps
     * every promise made before. So only a start that finds the service out of the foreground begins
     * the wait. Otherwise an item that ends within that wait of an update of the notification would
     * show the empty notification for nothing.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (playbackServiceStartArrived(stopped, finished, ::inForeground)) {
            ServiceStartArrival.Ignore -> return START_NOT_STICKY
            ServiceStartArrival.NotifyAndStop -> {
                // A start that [stop] found on its way, or one that came after it, while the service waited for that one. It
                // may be a foreground service's (the play button of a notification that is gone by now): it gets its
                // notification, and nothing else of a service that has ended.
                enterAndLeaveForeground()
                stop()
                // It may also be the start of a playback that began meanwhile, which then has no service: it asks again,
                // now that Android no longer gives its start to this one.
                if (stopped) AndroidMediaControls.serviceStopped()
                return START_NOT_STICKY
            }
            ServiceStartArrival.OwesNothing -> {
                mayOwe = false
                main.removeCallbacks(promiseDue)
            }
            ServiceStartArrival.MayOwe -> {
                mayOwe = true
                main.removeCallbacks(promiseDue)
                main.postDelayed(promiseDue, PROMISE_MS)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = AndroidMediaControls.session

    /**
     * The app was swiped away from the recent apps: playback ends with it. The playback closes its
     * session, which stops this service, once its stop report has reached the server: until then the
     * service in the foreground is what keeps Android from ending the app with the report unsent.
     * A playback that doesn't close in time is closed here.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val end = AndroidMediaControls.taskRemoved() ?: return finish()
        main.removeCallbacks(removedDue)
        removedDue = Runnable {
            end()
            finish()
        }
        main.postDelayed(removedDue, TASK_REMOVED_WAIT_MS)
    }

    /** Stops the service. From here on it is not the app's playback service: a playback that needs one starts another. */
    fun finish() {
        if (finished) return
        finished = true
        main.removeCallbacks(removedDue)
        // Asked before the sessions go, and Media3's notification with them: in the foreground now, it owes nothing.
        val owes = playbackServiceOwesNotification(mayOwe, inForeground())
        main.removeCallbacks(promiseDue)
        release()
        if (owes) enterAndLeaveForeground()
        stop()
    }

    /**
     * Stops the service, unless a start has reached Android that has not arrived here yet (a button of
     * the notification pressed this instant): that one may have promised a notification that nothing
     * here knows of, and Android crashes the app when a service stops with the promise open. Android
     * then leaves the service running, and [onStartCommand] keeps the promise and stops it (so does it for
     * every start that arrives until then, a later playback's too, which starts another service after it). A check
     * that costs nothing; the other way, an empty notification at every stop out of the foreground,
     * would show at each player closed after its end.
     */
    private fun stop() {
        stopped = when (playbackServiceStop(lastStartId)) {
            // No start has arrived yet: that one is owed its notification, which [finish] gave it.
            ServiceStop.Now -> {
                stopSelf()
                true
            }
            ServiceStop.UnlessAStartIsOnItsWay -> stopSelfResult(lastStartId)
        }
        if (!stopped) Log.i(TAG, "The playback service is not stopped yet: a start is on its way to it")
    }

    /**
     * There is no playback to serve: Android made the service again after the app died, or the play
     * button of a notification that outlived the app did. That notification (Media3's, of a paused
     * or ended playback, no longer the service's own) goes too: nothing is behind it any more.
     */
    fun finishWithoutSession() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
        finish()
    }

    /** Android ended the service (the app sat in the background not playing), or [finish] did. */
    override fun onDestroy() {
        main.removeCallbacks(promiseDue)
        main.removeCallbacks(removedDue)
        release()
        super.onDestroy()
    }

    /** Lets go of the sessions, which live on in the app, and of the app's reference to this service. */
    private fun release() {
        for (session in sessions) removeSession(session)
        clearListener()
        AndroidMediaControls.detach(this)
    }

    /**
     * Android ends the app when a service started as a foreground one stops, or lets seconds pass,
     * without having shown a notification. Who started the service how is not known here (see
     * [onStartCommand]), so whenever it is not in the foreground, where Media3 puts it while the
     * session plays, it enters it here with an empty notification and leaves it again at once, as
     * Media3 does for its own start intents. Android 12 and later refuse that to a service that was
     * not started as a foreground one while the app is in the background, which then promised nothing.
     */
    private fun keepForegroundPromise() {
        main.removeCallbacks(promiseDue)
        if (playbackServiceOwesNotification(mayOwe, inForeground())) enterAndLeaveForeground()
        mayOwe = false
    }

    private fun enterAndLeaveForeground() {
        try {
            val notifications = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            Util.ensureNotificationChannel(notifications, channel, getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID))
            // As little of a notification as Android takes: it is there for an instant, and says nothing. Android 12 and
            // later don't show one that is gone so soon; before that, at least it is silent and off the lock screen.
            val notification = NotificationCompat.Builder(this, channel)
                .setSmallIcon(R.drawable.media3_notification_small_icon)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setOngoing(false)
                .build()
            Util.setForegroundServiceNotification(this, PROMISE_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, "mediaPlayback")
            Util.stopForeground(this, true)
        } catch (e: IllegalStateException) {
            Log.i(TAG, "The playback service did not enter the foreground for a moment: $e")
        }
    }

    /**
     * Whether the service is in the foreground at this moment, as Android sees it. Media3's
     * [isPlaybackOngoing] is no answer: it says whether the service has been there at some time.
     */
    private fun inForeground(): Boolean {
        val me = ComponentName(this, javaClass)
        @Suppress("DEPRECATION") // it still answers for the app's own services, which is all that is asked
        val running = (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getRunningServices(Int.MAX_VALUE)
        return running.any { it.service == me && it.foreground }
    }

    private companion object {
        const val TAG = "PlaybackService"

        /** Well inside the time Android gives a foreground service to show its notification (5 s at the least). */
        const val PROMISE_MS = 2_500L

        /** Not Media3's own ids (1001 for the playback, 20938 for its own such notification). */
        const val PROMISE_NOTIFICATION_ID = 1002

        /** Longer than a playback waits for its stop report (two reports' timeouts and a second). */
        const val TASK_REMOVED_WAIT_MS = 10_000L
    }
}

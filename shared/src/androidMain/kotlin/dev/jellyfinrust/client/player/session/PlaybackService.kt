package dev.jellyfinrust.client.player.session

import android.app.NotificationManager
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

    /** It was started as a foreground service, and hasn't shown a notification yet. */
    private var promised = false
    private val promiseDue = Runnable { keepForegroundPromise() }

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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        noteForegroundPromise()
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
        release()
        keepForegroundPromise()
        stopSelf()
    }

    /** Android ended the service (the app sat in the background not playing), or [finish] did. */
    override fun onDestroy() {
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

    private fun noteForegroundPromise() {
        if (!AndroidMediaControls.takeForegroundPromise()) return
        promised = true
        // Media3 shows the playback's notification as soon as it sees the session play. If it doesn't (paused again meanwhile), this does.
        main.removeCallbacks(promiseDue)
        main.postDelayed(promiseDue, PROMISE_MS)
    }

    /**
     * Android ends the app when a service started as a foreground one stops, or lets seconds pass,
     * without having shown a notification. So one that Media3 hasn't put in the foreground enters
     * it here with an empty notification and leaves it again at once, as Media3 does for its own
     * start intents.
     */
    private fun keepForegroundPromise() {
        noteForegroundPromise()
        main.removeCallbacks(promiseDue)
        if (!promised) return
        promised = false
        if (isPlaybackOngoing) return
        try {
            val notifications = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            Util.ensureNotificationChannel(notifications, channel, getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID))
            val notification = NotificationCompat.Builder(this, channel)
                .setSmallIcon(R.drawable.media3_notification_small_icon)
                .setOnlyAlertOnce(true)
                .setOngoing(false)
                .build()
            Util.setForegroundServiceNotification(this, PROMISE_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, "mediaPlayback")
            Util.stopForeground(this, true)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "The playback service couldn't enter the foreground", e)
        }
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

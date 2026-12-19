package dev.jellyfinrust.client.player.session

import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Keeps the app playing while it is not on screen: a foreground service of type `mediaPlayback`,
 * which Media3 puts in the foreground while the session plays and whose notification (title,
 * picture, play/pause, seek bar) it draws. The session is [AndroidMediaControls]'s; the service
 * runs from when a player opens until it closes.
 */
class PlaybackService : MediaSessionService() {
    override fun onCreate() {
        super.onCreate()
        AndroidMediaControls.attach(this)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = AndroidMediaControls.session

    /** The app was swiped away from the recent apps: playback ends with it. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        AndroidMediaControls.taskRemoved()
        stopSelf()
    }

    override fun onDestroy() {
        AndroidMediaControls.detach(this)
        super.onDestroy()
    }
}

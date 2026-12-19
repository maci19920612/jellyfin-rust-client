package dev.jellyfinrust.client.player.session

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.ServiceStart
import dev.jellyfinrust.client.playback.foregroundLingerMs
import dev.jellyfinrust.client.playback.playbackServiceStart

/**
 * The media session of the playback on screen, and the [PlaybackService] that keeps it playing in
 * the background. A session lives from [open] to [MediaControls.Session.close]. The service is
 * started with it and enters the foreground at once (the app is on screen then, which Android 12
 * and later want for that), and is stopped with it, so no notification stays behind a closed player. In between Android may end the service, when the app sits in the background not
 * playing: the session lives on without it, and the service is started again when it plays again
 * (see [playbackServiceStart]).
 *
 * Everything here runs on the main thread, where Media3's session lives.
 */
class AndroidMediaControls(context: Context) : MediaControls {
    private val app = context.applicationContext

    override fun open(onCommand: (RemoteCommand) -> Unit): MediaControls.Session {
        val playback = Playback(onCommand)
        onMain { playback.start() }
        return playback
    }

    private inner class Playback(private val onCommand: (RemoteCommand) -> Unit) : MediaControls.Session {
        private var player: SessionPlayer? = null
        private var mediaSession: MediaSession? = null
        private var closed = false

        /** What was last shown. A player that opens is about to play. */
        private var status = NowPlayingStatus.Loading

        fun start() {
            if (closed) return
            current?.end() // one playback at a time: a session's id is taken until it is released
            val player = SessionPlayer(Looper.getMainLooper(), ::command).also { this.player = it }
            val builder = MediaSession.Builder(app, player)
            // A tap on the notification brings the app back as its launcher icon does.
            app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                builder.setSessionActivity(PendingIntent.getActivity(app, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            mediaSession = builder.build()
            current = this
            session = mediaSession
            // Loading, under the app's name, until the player screen knows what it plays. Media3 puts the service in the
            // foreground for a session that loads, and so does it now, while the app is on screen: Android 12 and later
            // refuse that to an app that was left more than a few seconds ago, as one may be when a slow start is over.
            player.show(NowPlaying(app.applicationInfo.loadLabel(app.packageManager).toString(), null, null, status, positionMs = 0, durationMs = 0, hasPrevious = false, hasNext = false))
            ensureService()
        }

        /** A command of a session that has ended (a late press) goes nowhere. */
        private fun command(command: RemoteCommand) {
            if (!closed) onCommand(command)
        }

        fun stopPlayback() = command(RemoteCommand.Stop)

        override fun update(now: NowPlaying) = onMain {
            if (closed) return@onMain
            status = now.status
            service?.let(::setLinger) // before the session shows the state, which Media3 then acts on
            player?.show(now)
            ensureService()
        }

        /**
         * How long [service] stays in the foreground when this playback stops playing: Media3's ten
         * minutes for a pause, no time at the end of the last item (see [foregroundLingerMs]).
         */
        @OptIn(UnstableApi::class)
        fun setLinger(service: PlaybackService) =
            service.setForegroundServiceTimeoutMs(foregroundLingerMs(status, MediaSessionService.DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS))

        override fun close() = onMain { end() }

        fun end() {
            if (closed) return
            closed = true
            if (current === this) {
                current = null
                session = null
            }
            val ended = mediaSession ?: return
            try {
                // It lets go of the sessions it has (this one, unless it started a moment ago or lost it) and is no longer the service from here on.
                service?.finish()
            } finally {
                // Whatever became of the service: a session that is not released keeps its id taken, and its notification.
                ended.release()
                player?.release()
            }
        }

        /** Gives the session to the service that runs, or starts one when the playback needs it. */
        private fun ensureService() {
            val mine = mediaSession ?: return
            val running = service
            if (running != null) {
                if (!running.isSessionAdded(mine)) running.addSession(mine)
                return
            }
            val intent = Intent(app, PlaybackService::class.java)
            var how = playbackServiceStart(status, running = false, refused = false)
            if (how == ServiceStart.Plain) {
                try {
                    app.startService(intent)
                } catch (_: IllegalStateException) {
                    // The app is in the background (play was pressed on a headset, long after a pause).
                    how = playbackServiceStart(status, running = false, refused = true)
                }
            }
            if (how == ServiceStart.Foreground) {
                try {
                    ContextCompat.startForegroundService(app, intent)
                    foregroundPromised = true
                } catch (e: IllegalStateException) {
                    // Android 12 and later say no to that too, unless the play came from the system's own controls. The sound
                    // plays, with nothing that keeps the app alive; the next change of the state asks again.
                    Log.w(TAG, "The playback service can't be started from the background; playback goes on without it", e)
                }
            }
        }
    }

    /** The one session and service of the process: Android creates the service itself, which then finds the session here. */
    internal companion object {
        private const val TAG = "MediaControls"
        private val main = Handler(Looper.getMainLooper())
        private var current: Playback? = null

        /** The service that runs; not one that was told to stop, which Android destroys a moment later. */
        private var service: PlaybackService? = null

        /** A service was started as a foreground one and hasn't been told yet: it must show a notification within seconds. */
        private var foregroundPromised = false

        var session: MediaSession? = null
            private set

        /** Always posted, in order: a player is opened while its screen is being composed, which must not wait for a session to be made. */
        private fun onMain(block: () -> Unit) {
            main.post(block)
        }

        /** The service has started: it shows the session, or ends at once when the player closed meanwhile (or Android restarted it after the app died). */
        fun attach(started: PlaybackService) {
            service = started
            val shown = session ?: return started.finish()
            current?.setLinger(started)
            if (!started.isSessionAdded(shown)) started.addSession(shown)
        }

        /** [ended] stops or is destroyed: a session that needs a service from now on starts another. */
        fun detach(ended: PlaybackService) {
            if (service === ended) service = null
        }

        /** Whether a service was started as a foreground one since this was last asked. */
        fun takeForegroundPromise(): Boolean = foregroundPromised.also { foregroundPromised = false }

        /**
         * The app was removed from the recent apps: the playback is told to stop, and closes its session when its stop
         * report is sent. The answer ends that playback's session whether it has or not; null when nothing plays.
         */
        fun taskRemoved(): (() -> Unit)? {
            val playback = current ?: return null
            playback.stopPlayback()
            return playback::end
        }
    }
}

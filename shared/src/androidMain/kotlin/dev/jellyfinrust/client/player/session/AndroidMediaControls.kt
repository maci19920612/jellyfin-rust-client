package dev.jellyfinrust.client.player.session

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.session.MediaSession
import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.RemoteCommand

/**
 * The media session of the playback on screen, and the [PlaybackService] that keeps it playing in
 * the background. A session lives from [open] to [MediaControls.Session.close]; the service is
 * started with it (the app is on screen then, which starting a service takes) and stopped with it,
 * so no notification stays behind a closed player.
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
            startService()
        }

        /** A command of a session that has ended (a late press) goes nowhere. */
        private fun command(command: RemoteCommand) {
            if (!closed) onCommand(command)
        }

        fun stopPlayback() = command(RemoteCommand.Stop)

        override fun update(now: NowPlaying) = onMain {
            if (closed) return@onMain
            player?.show(now)
            // The system stops the service of an app that sits paused in the background for long; playing again (on screen) brings it back.
            if (now.status != NowPlayingStatus.Paused) startService()
        }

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
                service?.let {
                    // Asked first: the service refuses to remove a session it doesn't have (it started a moment ago, or lost it).
                    if (it.isSessionAdded(ended)) it.removeSession(ended)
                    it.stopSelf()
                }
            } finally {
                // Whatever became of the service: a session that is not released keeps its id taken, and its notification.
                ended.release()
                player?.release()
            }
        }

        private fun startService() {
            val ended = mediaSession ?: return
            val running = service
            if (running != null) {
                if (!running.isSessionAdded(ended)) running.addSession(ended)
                return
            }
            try {
                app.startService(Intent(app, PlaybackService::class.java))
            } catch (_: IllegalStateException) {
                // Refused: the app is in the background and has no service. The next state tries again.
            }
        }
    }

    /** The one session and service of the process: Android creates the service itself, which then finds the session here. */
    internal companion object {
        private val main = Handler(Looper.getMainLooper())
        private var current: Playback? = null
        private var service: PlaybackService? = null

        var session: MediaSession? = null
            private set

        /** Always posted, in order: a player is opened while its screen is being composed, which must not wait for a session to be made. */
        private fun onMain(block: () -> Unit) {
            main.post(block)
        }

        /** The service has started: it shows the session, or ends at once when the player closed meanwhile (or Android restarted it after the app died). */
        fun attach(started: PlaybackService) {
            service = started
            session?.let(started::addSession) ?: started.stopSelf()
        }

        fun detach(ended: PlaybackService) {
            if (service === ended) service = null
        }

        fun taskRemoved() {
            current?.stopPlayback()
        }
    }
}

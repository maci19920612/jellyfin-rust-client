package dev.jellyfinrust.client.player.session

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.sessionItemIndex
import dev.jellyfinrust.client.playback.sessionSeekCommand
import dev.jellyfinrust.client.ui.player.FAST_FORWARD_MS
import dev.jellyfinrust.client.ui.player.REWIND_MS

/**
 * What the media session takes for the player: no player itself, but the player screen's state
 * ([show]) in Media3's terms, with every command handed to [onCommand]. So the notification, the
 * lock screen and a headset steer playback the way the screen's own controls do, and show what the
 * screen shows: a transcode's position in the file, and "buffering" (not "stopped") between two
 * episodes, which keeps the service in the foreground.
 *
 * The episodes before and after are stand-in entries of the playlist, there only so that the
 * system offers its previous and next buttons.
 */
@OptIn(UnstableApi::class)
internal class SessionPlayer(looper: Looper, private val onCommand: (RemoteCommand) -> Unit) : SimpleBasePlayer(looper) {
    private val handler = Handler(looper)
    private var now: NowPlaying? = null
    private var shownAtMs = 0L

    /** Built once per item and picture: the session decodes the picture again for every new metadata object. */
    private var metadata: MediaMetadata = MediaMetadata.EMPTY
    private var metadataOf: NowPlaying? = null

    /** A command the player screen hasn't answered with a new state yet. */
    private var pending: SettableFuture<Unit>? = null

    /** The player screen's state changed; call it on the session's thread. */
    fun show(next: NowPlaying) {
        now = next
        shownAtMs = SystemClock.elapsedRealtime()
        pending?.set(Unit)
        pending = null
        invalidateState()
    }

    override fun getState(): State {
        // Nothing to play yet: idle, and no command is offered but the app's own release.
        val n = now ?: return State.Builder().setAvailableCommands(Player.Commands.Builder().add(Player.COMMAND_RELEASE).build()).build()
        val playing = n.status == NowPlayingStatus.Playing
        val commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
                // The app's own, when the session has ended: without it SimpleBasePlayer.release() does nothing.
                Player.COMMAND_RELEASE,
            )
            .addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, n.durationMs > 0)
            .addIf(Player.COMMAND_SEEK_BACK, n.durationMs > 0)
            .addIf(Player.COMMAND_SEEK_FORWARD, n.durationMs > 0)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, n.hasPrevious)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, n.hasPrevious)
            .addIf(Player.COMMAND_SEEK_TO_NEXT, n.hasNext)
            .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, n.hasNext)
            .build()
        // Counted on from when it was shown: this is asked for at any time, not only when the state changes.
        val position = n.positionMs + if (playing) SystemClock.elapsedRealtime() - shownAtMs else 0
        val playlist = buildList {
            if (n.hasPrevious) add(neighbour("previous"))
            add(
                MediaItemData.Builder("current")
                    .setMediaItem(MediaItem.Builder().setMediaId("current").setMediaMetadata(metadataFor(n)).build())
                    .setMediaMetadata(metadataFor(n))
                    .setDurationUs(if (n.durationMs > 0) n.durationMs * 1000 else C.TIME_UNSET)
                    .setIsSeekable(n.durationMs > 0)
                    .build(),
            )
            if (n.hasNext) add(neighbour("next"))
        }
        return State.Builder()
            .setAvailableCommands(commands)
            // An ended item is shown as a paused one: "play" then asks the player screen, which starts it again.
            .setPlayWhenReady(n.status == NowPlayingStatus.Playing || n.status == NowPlayingStatus.Loading, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (n.status == NowPlayingStatus.Loading) Player.STATE_BUFFERING else Player.STATE_READY)
            .setPlaylist(playlist)
            .setCurrentMediaItemIndex(sessionItemIndex(n))
            .setContentPositionMs(if (playing) PositionSupplier.getExtrapolating(position, 1f) else PositionSupplier.getConstant(position))
            // The steps of the screen's own rewind and fast-forward buttons.
            .setSeekBackIncrementMs(REWIND_MS)
            .setSeekForwardIncrementMs(FAST_FORWARD_MS)
            // "Previous" is the previous episode wherever this one is, as the screen's button; past this position Media3 starts this one again.
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
            .build()
    }

    private fun metadataFor(n: NowPlaying): MediaMetadata {
        val of = metadataOf
        if (of == null || of.title != n.title || of.subtitle != n.subtitle || of.artwork != n.artwork) {
            metadata = MediaMetadata.Builder()
                .setTitle(n.title)
                .setArtist(n.subtitle)
                .setArtworkData(n.artwork?.bytes, n.artwork?.let { MediaMetadata.PICTURE_TYPE_FRONT_COVER })
                .build()
            metadataOf = n
        }
        return metadata
    }

    private fun neighbour(id: String) = MediaItemData.Builder(id).setMediaItem(MediaItem.Builder().setMediaId(id).build()).build()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> =
        send(if (playWhenReady) RemoteCommand.Play else RemoteCommand.Pause)

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> =
        send(sessionSeekCommand(now, mediaItemIndex, positionMs.takeIf { it != C.TIME_UNSET }))

    /** The session has ended: nothing waits for an answer any more, and Media3 lets go of the listeners. */
    override fun handleRelease(): ListenableFuture<*> {
        handler.removeCallbacksAndMessages(null)
        pending?.set(Unit)
        pending = null
        now = null
        return Futures.immediateVoidFuture()
    }

    /**
     * Hands [command] to the player screen. Until it answers with a new state ([show]), Media3 shows
     * what the command asked for; without that it would show the old state again for a moment (a
     * pause button turning back to play and to pause). A command that changes nothing ends by itself.
     */
    private fun send(command: RemoteCommand): ListenableFuture<*> {
        pending?.set(Unit)
        val answered = SettableFuture.create<Unit>()
        pending = answered
        handler.postDelayed({ answered.set(Unit) }, ANSWER_WAIT_MS)
        onCommand(command)
        return answered
    }

    private companion object {
        const val ANSWER_WAIT_MS = 1_000L
    }
}

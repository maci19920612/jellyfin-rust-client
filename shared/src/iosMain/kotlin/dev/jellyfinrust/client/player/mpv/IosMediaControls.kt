@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.Artwork
import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.ui.player.FAST_FORWARD_MS
import dev.jellyfinrust.client.ui.player.REWIND_MS
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSNumber
import platform.Foundation.create
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeVideo
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyMediaType
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandEvent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * What the lock screen and Control Centre show of a playback ([NowPlaying] without its picture),
 * as `MPNowPlayingInfoCenter` takes it. iOS counts the position on by itself from the elapsed time
 * and the rate, so it is told again only when either changes.
 */
internal fun nowPlayingInfo(now: NowPlaying): Map<Any?, Any?> = buildMap {
    put(MPMediaItemPropertyTitle, now.title)
    now.subtitle?.let { put(MPMediaItemPropertyArtist, it) }
    if (now.durationMs > 0) put(MPMediaItemPropertyPlaybackDuration, NSNumber(double = now.durationMs / 1000.0))
    put(MPNowPlayingInfoPropertyElapsedPlaybackTime, NSNumber(double = now.positionMs / 1000.0))
    put(MPNowPlayingInfoPropertyPlaybackRate, NSNumber(double = if (now.status == NowPlayingStatus.Playing) 1.0 else 0.0))
    put(MPNowPlayingInfoPropertyDefaultPlaybackRate, NSNumber(double = 1.0))
    put(MPNowPlayingInfoPropertyMediaType, NSNumber(unsignedInteger = MPNowPlayingInfoMediaTypeVideo))
}

/**
 * The phone's Now Playing (lock screen, Control Centre) and remote commands (their buttons, a
 * headset's, CarPlay's) for the playback on screen. They work only while the app's audio session
 * is the active, non-mixing one, which [IosPlaybackSession] sees to.
 *
 * The tests only see that the system takes these calls: what the lock screen shows, and its buttons,
 * need a device (there is no Now Playing without an app that sounds).
 */
class IosMediaControls : MediaControls {
    override fun open(onCommand: (RemoteCommand) -> Unit): MediaControls.Session = Playback(onCommand)

    private class Playback(private val onCommand: (RemoteCommand) -> Unit) : MediaControls.Session {
        private val center = MPRemoteCommandCenter.sharedCommandCenter()
        private val targets = mutableListOf<Pair<MPRemoteCommand, Any>>()

        @kotlin.concurrent.Volatile
        private var closed = false
        private var pictureOf: Artwork? = null
        private var picture: MPMediaItemArtwork? = null

        init {
            center.skipBackwardCommand.preferredIntervals = listOf(NSNumber(double = REWIND_MS / 1000.0))
            center.skipForwardCommand.preferredIntervals = listOf(NSNumber(double = FAST_FORWARD_MS / 1000.0))
            handle(center.playCommand) { RemoteCommand.Play }
            handle(center.pauseCommand) { RemoteCommand.Pause }
            handle(center.togglePlayPauseCommand) { RemoteCommand.TogglePause }
            handle(center.skipBackwardCommand) { RemoteCommand.SeekBy(-REWIND_MS) }
            handle(center.skipForwardCommand) { RemoteCommand.SeekBy(FAST_FORWARD_MS) }
            handle(center.changePlaybackPositionCommand) { event ->
                (event as? MPChangePlaybackPositionCommandEvent)?.let { RemoteCommand.SeekTo((it.positionTime * 1000).toLong()) }
            }
            handle(center.nextTrackCommand) { RemoteCommand.Next }
            handle(center.previousTrackCommand) { RemoteCommand.Previous }
            // Until the first state says which episodes there are.
            center.nextTrackCommand.enabled = false
            center.previousTrackCommand.enabled = false
        }

        /** [command] asks the player for [toCommand]'s answer, on the main thread; iOS is answered at once. */
        private fun handle(command: MPRemoteCommand, toCommand: (MPRemoteCommandEvent) -> RemoteCommand?) {
            command.enabled = true
            val target = command.addTargetWithHandler { event ->
                val asked = event?.let(toCommand)
                if (asked == null || closed) {
                    MPRemoteCommandHandlerStatusCommandFailed
                } else {
                    dispatch_async(dispatch_get_main_queue()) { if (!closed) onCommand(asked) }
                    MPRemoteCommandHandlerStatusSuccess
                }
            }
            targets += command to target
        }

        override fun update(now: NowPlaying) {
            if (closed) return
            center.nextTrackCommand.enabled = now.hasNext
            center.previousTrackCommand.enabled = now.hasPrevious
            center.changePlaybackPositionCommand.enabled = now.durationMs > 0
            val info = nowPlayingInfo(now).toMutableMap()
            pictureFor(now.artwork)?.let { info[MPMediaItemPropertyArtwork] = it }
            MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = info
        }

        /** Decoded once per picture; null when the bytes are no picture. */
        private fun pictureFor(artwork: Artwork?): MPMediaItemArtwork? {
            if (artwork !== pictureOf) {
                pictureOf = artwork
                picture = artwork?.let(::decode)
            }
            return picture
        }

        private fun decode(artwork: Artwork): MPMediaItemArtwork? {
            if (artwork.bytes.isEmpty()) return null
            val data = artwork.bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = artwork.bytes.size.toULong()) }
            val image = UIImage.imageWithData(data) ?: return null // bytes that are no picture
            return MPMediaItemArtwork(boundsSize = image.size) { image }
        }

        override fun close() {
            if (closed) return
            closed = true
            for ((command, target) in targets) command.removeTarget(target)
            targets.clear()
            MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
        }
    }
}

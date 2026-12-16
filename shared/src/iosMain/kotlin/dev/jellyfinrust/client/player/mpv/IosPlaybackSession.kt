@file:OptIn(ExperimentalForeignApi::class)

package dev.jellyfinrust.client.player.mpv

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionModeMoviePlayback
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObjectProtocol

/**
 * The player's place among the phone's other sounds: it plays with the mute switch on, as a video
 * app should, and pauses for a call, for unplugged headphones and when the user leaves the app. It
 * stays paused until the user plays again.
 */
internal class IosPlaybackSession(pause: () -> Unit, onBackground: (Boolean) -> Unit) {
    private val center = NSNotificationCenter.defaultCenter
    private val observers: List<NSObjectProtocol> = listOf(
        observe(AVAudioSessionInterruptionNotification) {
            if (it.number(AVAudioSessionInterruptionTypeKey) == AVAudioSessionInterruptionTypeBegan) pause()
        },
        observe(AVAudioSessionRouteChangeNotification) {
            if (it.number(AVAudioSessionRouteChangeReasonKey) == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) pause()
        },
        // Handled before the notification returns: the app may not use the GPU after that.
        observe(UIApplicationDidEnterBackgroundNotification) {
            pause()
            onBackground(true)
        },
        observe(UIApplicationWillEnterForegroundNotification) { onBackground(false) },
    )

    private fun observe(name: String?, block: (NSNotification) -> Unit): NSObjectProtocol =
        center.addObserverForName(name, `object` = null, queue = null) { it?.let(block) }

    /** Takes the sound; other apps' music stops. May take a moment: not on the main thread. */
    fun activate() {
        val audio = AVAudioSession.sharedInstance()
        audio.setCategory(AVAudioSessionCategoryPlayback, mode = AVAudioSessionModeMoviePlayback, options = 0uL, error = null)
        audio.setActive(true, error = null)
    }

    /** Gives the sound back, so music another app was playing may go on. Call it once the player makes no sound. */
    fun deactivate() {
        AVAudioSession.sharedInstance()
            .setActive(false, withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, error = null)
    }

    /** Stops listening. */
    fun close() = observers.forEach(center::removeObserver)
}

private fun NSNotification.number(key: String?): ULong? = (userInfo?.get(key) as? NSNumber)?.unsignedIntegerValue

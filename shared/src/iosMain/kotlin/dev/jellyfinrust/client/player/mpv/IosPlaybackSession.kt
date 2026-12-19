@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.platform.IosAppState
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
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
import platform.Foundation.NSError
import platform.Foundation.NSLock
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.darwin.NSObjectProtocol

/**
 * The player's place among the phone's other sounds: it plays with the mute switch on, as a video
 * app should, and pauses for a call and for unplugged headphones, staying paused until the user
 * plays again. When the user leaves the app the sound plays on (the app has the `audio` background
 * mode, and the audio session stays active); [onBackground] says when, for what may not go on there.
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
    )

    /** Told before iOS's notification returns: the app may not use the GPU after that. */
    private val appState = IosAppState.observe { foreground -> onBackground(!foreground) }

    /**
     * Whether the app was in the background when this began to listen. Whatever changed since was
     * told to `onBackground`; what changed before never is.
     */
    val beganInBackground: Boolean get() = !appState.inForeground

    private fun observe(name: String?, block: (NSNotification) -> Unit): NSObjectProtocol =
        center.addObserverForName(name, `object` = null, queue = null) { it?.let(block) }

    /**
     * Takes the sound; other apps' music stops. False while a call has it, when nothing may play.
     * May take a moment: not on the main thread.
     */
    fun activate(): Boolean = audioUsers.add(this) != INSUFFICIENT_PRIORITY

    /** Gives the sound back, so music another app was playing may go on. Call it once the player makes no sound. */
    fun deactivate() = audioUsers.remove(this)

    /** Stops listening. */
    fun close() {
        observers.forEach(center::removeObserver)
        appState.stop()
    }
}

/**
 * The players using the phone's one audio session. A player may still be closing when the next one
 * plays, so the session ends only with its last user. [setActive] is told to start (again, on every
 * [add]) or to end it.
 */
internal class AudioUsers<T>(private val setActive: (Boolean) -> T) {
    private val lock = NSLock()
    private val users = mutableSetOf<Any>()

    fun add(user: Any): T = locked {
        users += user
        setActive(true)
    }

    fun remove(user: Any) = locked {
        if (users.remove(user) && users.isEmpty()) setActive(false)
    }

    private inline fun <R> locked(block: () -> R): R {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

/** `AVAudioSessionErrorCodeInsufficientPriority` (`!pri`), which the Kotlin bindings lack. */
private const val INSUFFICIENT_PRIORITY = 0x21707269L

/** Answers the error's code, or null when it went well. */
private val audioUsers = AudioUsers { active ->
    memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        val audio = AVAudioSession.sharedInstance()
        val done = if (active) {
            audio.setCategory(AVAudioSessionCategoryPlayback, mode = AVAudioSessionModeMoviePlayback, options = 0uL, error = error.ptr) &&
                audio.setActive(true, error = error.ptr)
        } else {
            audio.setActive(false, withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, error = error.ptr)
        }
        val failure = if (done) null else error.value
        if (failure != null) mpvLog("audio session (active=$active): ${failure.localizedDescription}")
        failure?.code
    }
}

private fun NSNotification.number(key: String?): ULong? = (userInfo?.get(key) as? NSNumber)?.unsignedIntegerValue

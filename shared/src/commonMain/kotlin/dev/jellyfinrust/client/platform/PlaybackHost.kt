package dev.jellyfinrust.client.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

/** What the platform needs to know of the player for its picture in picture window. */
data class PipPlayerState(
    /** The window's button pauses; else it plays. */
    val isPlaying: Boolean = false,
    /** The video's shape, which the window takes; 0 until known. */
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    /** Leaving the app now opens the window. */
    val autoEnterEnabled: Boolean = false,
)

/** What a player hears from the platform, on the main thread. */
interface PlaybackHostListener {
    /**
     * Whether the app can be seen, told when it changes. It can't once it is left or the screen is off; it still can in the
     * picture in picture window.
     */
    fun onAppVisible(visible: Boolean)

    /** The play and pause button of the picture in picture window. */
    fun onPipPlayPause()

    /** The user closed the picture in picture window. */
    fun onPipClosed()
}

/** What the platform does around a player when the app is left. Only one player is attached at a time. */
interface PlaybackHost {
    /** The player can go on as sound alone, where playback may go on in the background (Android and iOS). */
    val supportsSoundOnly: Boolean get() = false

    val supportsPictureInPicture: Boolean get() = false

    /** The app is shown in the picture in picture window. */
    val inPip: StateFlow<Boolean> get() = NotInPip

    /** [listener] hears of everything from now on, until the answer is called. */
    fun attach(listener: PlaybackHostListener): () -> Unit = {}

    fun updatePipState(state: PipPlayerState) = Unit

    /** Opens the picture in picture window now (the player's button). */
    fun enterPictureInPicture() = Unit

    /** Closes the picture in picture window, if it is open: nothing plays in it any more. */
    fun exitPictureInPicture() = Unit

    /** A pause was reported because the app was left: [pending] until the report is sent, for which the app must keep running. */
    fun setReportPending(pending: Boolean) = Unit
}

private val NotInPip: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

object NoPlaybackHost : PlaybackHost

/**
 * The [PlaybackHost] of Android and iOS: the platform calls the `on...` functions, on the main thread, and sets what the
 * player's requests do.
 */
class MutablePlaybackHost(
    override val supportsSoundOnly: Boolean,
    override val supportsPictureInPicture: Boolean,
    private val onReportPending: (Boolean) -> Unit = {},
) : PlaybackHost {
    private val pipMode = MutableStateFlow(false)
    override val inPip: StateFlow<Boolean> = pipMode.asStateFlow()

    private val currentPipState = MutableStateFlow(PipPlayerState())
    val pipState: StateFlow<PipPlayerState> = currentPipState.asStateFlow()

    /** How many reports are on their way: the app may be left again before the first is sent. Only on the main thread. */
    private var pendingReports = 0

    @Volatile
    private var listener: PlaybackHostListener? = null

    /** Set by the activity while it exists. */
    @Volatile
    var enterPip: (() -> Unit)? = null

    @Volatile
    var exitPip: (() -> Unit)? = null

    override fun attach(listener: PlaybackHostListener): () -> Unit {
        this.listener = listener
        return {
            if (this.listener === listener) {
                this.listener = null
                currentPipState.value = PipPlayerState()
            }
        }
    }

    override fun updatePipState(state: PipPlayerState) {
        currentPipState.value = state
    }

    override fun enterPictureInPicture() {
        enterPip?.invoke()
    }

    override fun exitPictureInPicture() {
        if (pipMode.value) exitPip?.invoke()
    }

    /** Each report's own beginning is passed on (the time for an earlier one may have run out), and only the last one's end. */
    override fun setReportPending(pending: Boolean) {
        pendingReports += if (pending) 1 else -1
        if (pending || pendingReports == 0) onReportPending(pending)
    }

    fun onAppVisible(visible: Boolean) {
        listener?.onAppVisible(visible)
    }

    fun onPipModeChanged(inPip: Boolean) {
        pipMode.value = inPip
    }

    fun onPipPlayPause() {
        listener?.onPipPlayPause()
    }

    fun onPipClosed() {
        listener?.onPipClosed()
    }
}

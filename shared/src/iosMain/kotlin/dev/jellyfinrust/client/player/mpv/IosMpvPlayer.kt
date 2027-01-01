@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.platform.IosAppState
import dev.jellyfinrust.client.playback.externalSubtitleIndex
import dev.jellyfinrust.client.player.mpv.native.mpv_command
import dev.jellyfinrust.client.player.mpv.native.mpv_command_async
import dev.jellyfinrust.client.player.mpv.native.mpv_create
import dev.jellyfinrust.client.player.mpv.native.mpv_event_end_file
import dev.jellyfinrust.client.player.mpv.native.mpv_event_log_message
import dev.jellyfinrust.client.player.mpv.native.mpv_event_property
import cnames.structs.mpv_handle
import dev.jellyfinrust.client.player.mpv.native.mpv_initialize
import dev.jellyfinrust.client.player.mpv.native.mpv_observe_property
import dev.jellyfinrust.client.player.mpv.native.mpv_request_log_messages
import dev.jellyfinrust.client.player.mpv.native.mpv_set_option_string
import dev.jellyfinrust.client.player.mpv.native.mpv_set_property_string
import dev.jellyfinrust.client.player.mpv.native.mpv_terminate_destroy
import dev.jellyfinrust.client.player.mpv.native.mpv_wait_event
import dev.jellyfinrust.client.player.mpv.native.mpv_wakeup
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSLock
import platform.Foundation.NSThread
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_sync
import platform.posix.LC_NUMERIC
import platform.posix.setlocale
import platform.posix.usleep
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The iOS player: libmpv as on desktop (one handle, one event thread that turns mpv's events into
 * [state], and one command queue, so no call ever blocks the caller), drawing with the GPU through
 * [renderer] and following the phone's audio session ([IosPlaybackSession]).
 *
 * In the background the sound plays on and the picture doesn't: see [setInBackground].
 */
class IosMpvPlayer(
    private val options: List<Pair<String, String>>,
    /** Keeps the app running in the background while nothing sounds for a moment (see [BackgroundTime]). */
    private val backgroundTime: BackgroundTime = NoBackgroundTime,
) : VideoPlayer {
    private val handle: CPointer<mpv_handle> = run {
        setlocale(LC_NUMERIC, "C") // mpv refuses to start unless numbers are formatted the C way
        mpv_create() ?: throw IllegalStateException("The video player couldn't start.")
    }
    private val reducer = MpvStateReducer()
    private val reducerLock = NSLock()
    private val current = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = current.asStateFlow()
    override val endsWhenCutOff: Boolean get() = true
    private val skips = MpvSkips()
    private val started = TimeSource.Monotonic.markNow()
    private val released = AtomicBoolean(false)
    private val commands = dispatch_queue_create("dev.jellyfinrust.mpv.commands", null)

    /** Subtitles to add once the file being opened has loaded. */
    @Volatile
    private var pendingSubtitles: List<ExternalSubtitle> = emptyList()

    // Position throttling; used only on the event thread (declared before it starts).
    private var latestPosition: Double? = null
    private var positionDirty = false
    private var lastPositionPublish: TimeMark? = null

    /** The render context exists before any file plays, as `vo=libmpv` requires. */
    internal val renderer: MpvGlRenderer = initialize(options)
    private val eventsEnded = dispatch_semaphore_create(0)

    /** The app is not on screen; the video track is off then. Before [session], whose notifications set it. */
    @Volatile
    private var inBackground = !IosAppState.inForeground
    private val backgroundLock = NSLock()

    /** [session] has told where the app is ([setInBackground]): that is newer than anything known from before. Under [backgroundLock]. */
    private var toldWhereTheAppIs = false
    private val session: IosPlaybackSession = IosPlaybackSession(pause = { setPaused(true) }, onBackground = ::setInBackground)

    init {
        // The app may have left the screen (or come back) while this was being made, before [session] listened: nobody heard
        // of it then, so what was true when it began to listen is taken now. Unless it has told of a change since: that
        // stands, and nothing known from before it may bring the picture back in the background.
        locked {
            if (!toldWhereTheAppIs) {
                inBackground = session.beganInBackground
                renderer.setInBackground(inBackground)
            }
        }
        NSThread {
            runEvents()
            dispatch_semaphore_signal(eventsEnded)
        }.apply {
            name = "mpv-events"
            start()
        }
    }

    private fun initialize(options: List<Pair<String, String>>): MpvGlRenderer = try {
        for ((name, value) in options) {
            val result = mpv_set_option_string(handle, name, value)
            // Some options don't exist in every build (osc needs Lua); none of them is essential but vo.
            if (result < 0) mpvLog("option $name=$value: ${mpvError(result)}")
        }
        mpv_request_log_messages(handle, "warn")
        val result = mpv_initialize(handle)
        if (result < 0) throw IllegalStateException("The video player couldn't start: ${mpvError(result)}")
        for ((name, format) in OBSERVED) mpv_observe_property(handle, 0uL, name, format.toUInt())
        MpvGlRenderer(handle)
    } catch (e: Throwable) {
        mpv_terminate_destroy(handle)
        throw e
    }

    override fun open(source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long) {
        if (released.load()) return
        atSkippedEnd = false
        update { reducer.onOpen(it, startPositionMs) }
        submit {
            skips.forget()
            if (!mayPlay()) setProperty("pause", flag(true))
            pendingSubtitles = subtitles
            for ((name, value) in fileOptions(startPositionMs)) setProperty(name, value)
            // A file that starts in the background (the next episode) starts without its picture, as one that was playing goes on.
            setProperty("vid", videoTrack())
            if (inBackground) backgroundTime.begin()
            command(
                "loadfile",
                when (source) {
                    is PlaybackSource.Local -> source.path
                    is PlaybackSource.Remote -> source.url
                },
            )
        }
    }

    override fun setPaused(paused: Boolean) {
        if (!paused && atSkippedEnd) leaveSkippedEnd()
        submit { setProperty("pause", flag(paused || !mayPlay())) }
    }

    /** What is left was skipped: it is paused, and that is the end ([pauseAtEnd]). Set before [inBackground] is read, so an app that is left at this moment finds it ([setInBackground]), or is seen as left here. */
    @Volatile
    private var atSkippedEnd = false

    override fun pauseAtEnd() {
        if (released.load()) return
        atSkippedEnd = true
        if (inBackground) backgroundTime.begin()
        setPaused(true)
    }

    /** It plays on from before the skipped end: the time is given back. Not for another file, which goes on needing it until it sounds. */
    private fun leaveSkippedEnd() {
        atSkippedEnd = false
        backgroundTime.end()
    }

    /**
     * Takes the sound, which a call or another app may have taken meanwhile. False during a call:
     * the player then stays paused until it is played again. In the background too (a play from
     * the lock screen, the next episode): the session is still the app's there.
     */
    private fun mayPlay(): Boolean = session.activate()

    /**
     * The app left the screen ([background]) or is back on it. Called before the notification
     * returns, on the main thread.
     *
     * In the background the sound plays on, and nothing of the picture may: iOS ends an app that
     * uses the GPU there, and it ends the hardware decoder's session, after which mpv would decode
     * in software for the rest of the file. So the video track is switched off (`vid=no`): mpv then
     * decodes no video at all and has nothing to draw. Back on screen the track is switched on
     * again, and mpv starts a new decoder (in hardware) and picks the picture up at the playing
     * position; the sound is not interrupted by either.
     *
     * The order matters. Leaving: the renderer stops last and waits for its last frame, so no GPU
     * work is left when this returns; the track goes off on the command queue, a moment later,
     * which only costs mpv a few frames nobody draws. Coming back: the renderer draws again before
     * the track is on, so the first new frame has somewhere to go.
     */
    private fun setInBackground(background: Boolean) = locked {
        toldWhereTheAppIs = true
        inBackground = background
        if (background) {
            // Left at the end of an episode, while the next one is still looked up: nothing sounds that would keep the app running.
            if (current.value.status == PlayerStatus.Ended || atSkippedEnd) backgroundTime.begin()
            submit { setProperty("vid", videoTrack()) }
            renderer.setInBackground(true)
        } else {
            renderer.setInBackground(false)
            submit { setProperty("vid", videoTrack()) }
            backgroundTime.end()
        }
    }

    private inline fun locked(block: () -> Unit) {
        backgroundLock.lock()
        try {
            block()
        } finally {
            backgroundLock.unlock()
        }
    }

    /** The `vid` for where the app is now; read when the command runs, so a quick leave-and-return ends on the right one. */
    private fun videoTrack(): String = if (inBackground) "no" else "auto"

    /** Whether mpv has a video track selected; for tests. */
    internal val videoTrackOn: Boolean get() = handle.property("vid").let { it != null && it != "no" }

    /** Whether mpv is told to pause, whatever it is doing at the moment; for tests. */
    internal val pauseOn: Boolean get() = handle.property("pause") == "yes"

    /** mpv's place for the subtitles, 100 unless they are raised; for tests. */
    internal val subtitlePosition: String? get() = handle.property("sub-pos")

    override fun seekTo(ms: Long) {
        if (atSkippedEnd) leaveSkippedEnd()
        submit {
            skips.onSeek(ms, milliseconds("duration"), started.elapsedNow().inWholeMilliseconds)
            leaveEnd()
            command("seek", mpvSeconds(ms.coerceAtLeast(0)), "absolute")
        }
    }

    override fun seekBy(deltaMs: Long) {
        if (atSkippedEnd) leaveSkippedEnd()
        submit {
            val target = skips.onSkip(milliseconds("time-pos"), deltaMs, milliseconds("duration"), started.elapsedNow().inWholeMilliseconds)
            leaveEnd()
            if (target != null) command("seek", mpvSeconds(target), "absolute") else command("seek", mpvSeconds(deltaMs), "relative")
        }
    }

    /** A property that mpv gives in seconds. */
    private fun milliseconds(name: String): Long? = handle.property(name)?.toDoubleOrNull()?.let { (it * 1000).toLong() }

    override fun setVolume(percent: Int) = submit { setProperty("volume", percent.coerceIn(0, 100).toString()) }

    override fun setMuted(muted: Boolean) = submit { setProperty("mute", flag(muted)) }

    override fun selectAudio(id: Int) = submit { setProperty("aid", id.toString()) }

    override fun selectSubtitle(id: Int?) = submit { setProperty("sid", id?.toString() ?: "no") }

    override fun setSubtitleLift(lift: Float) = submit { setProperty("sub-pos", mpvSubtitlePosition(lift)) }

    override fun stop() {
        atSkippedEnd = false
        submit {
            // Nothing sounds until the next file plays (the next episode is asked for meanwhile): the app must not be suspended in between.
            if (inBackground) backgroundTime.begin()
            command("stop")
        }
    }

    /**
     * Stops rendering, ends the commands and the event thread and destroys the handle, once nothing
     * can use it any more. It waits for all of that: call it off the main thread.
     *
     * In the background (the sleep timer ends playback with the phone locked) the last part waits
     * for the app to be back on screen: freeing the picture's GPU objects there would have iOS end
     * the app, and the handle can't go before them. What sounds ends at once, and the audio session
     * is given back, so iOS may suspend the app; the thread that called sleeps until the return. A
     * player made on that return shares nothing with this one but the audio session, which this one
     * has left by then.
     */
    override fun release() {
        if (!released.compareAndSet(expectedValue = false, newValue = true)) return
        dispatch_sync(commands) {} // the command that is running; the ones behind it do nothing now
        mpv_wakeup(handle)
        dispatch_semaphore_wait(eventsEnded, DISPATCH_TIME_FOREVER)
        renderer.stop()
        if (!renderer.release()) {
            command("stop")
            // mpv closes its sound output once it idles; the session is given back after that, as on screen.
            var waits = 0
            while (handle.property("idle-active") != "yes" && waits++ < IDLE_WAITS) usleep(RETRY_US)
            session.deactivate()
            backgroundTime.end()
            // The session's notifications still tell the renderer when the app is back.
            do usleep(RETRY_US) while (!renderer.release())
        }
        session.close() // until now, as the renderer must know when the app leaves the screen
        mpv_terminate_destroy(handle)
        session.deactivate()
        backgroundTime.end()
    }

    private fun runEvents() {
        while (!released.load()) {
            val event = mpv_wait_event(handle, if (positionDirty) POSITION_INTERVAL_S else -1.0)?.pointed ?: continue
            val data = event.data
            when (event.event_id.toInt()) {
                MpvConstants.EVENT_SHUTDOWN -> return
                MpvConstants.EVENT_LOG_MESSAGE -> data?.reinterpret<mpv_event_log_message>()?.pointed?.let {
                    mpvLog("[${it.prefix?.toKString()}] ${it.level?.toKString()}: ${it.text?.toKString()?.trimEnd()}")
                }
                MpvConstants.EVENT_COMMAND_REPLY -> if (event.error < 0) mpvLog("sub-add failed: ${mpvError(event.error)}")
                MpvConstants.EVENT_START_FILE -> {
                    renderer.blank()
                    update { reducer.onStartFile(it) }
                }
                MpvConstants.EVENT_FILE_LOADED -> {
                    update { reducer.onFileLoaded(it) }
                    addPendingSubtitles()
                    backgroundTime.end() // it sounds again
                }
                MpvConstants.EVENT_END_FILE -> data?.reinterpret<mpv_event_end_file>()?.pointed?.let { end ->
                    update { reducer.onEndFile(it, end.reason.toInt(), end.error) }
                    if (end.error < 0) backgroundTime.end() // it failed: nothing is coming
                }
                MpvConstants.EVENT_PROPERTY_CHANGE -> data?.reinterpret<mpv_event_property>()?.pointed?.let {
                    onPropertyChange(it.name?.toKString().orEmpty(), value(it.format.toInt(), it.data))
                }
            }
            publishPosition()
        }
    }

    private fun onPropertyChange(name: String, value: Any?) {
        when (name) {
            "time-pos" -> {
                // At its end some versions of mpv go back to an earlier picture by themselves, which is not where the user is.
                if (current.value.status == PlayerStatus.Ended && (value as? Double ?: 0.0) < (latestPosition ?: 0.0)) return
                latestPosition = value as? Double
                positionDirty = true
                if (skips.toTheEnd) askForEnd()
            }
            "pause" -> if (!skips.toTheEnd || !askForEnd { reducer.onProperty(it, name, value) }) update { reducer.onProperty(it, name, value) }
            "track-list" -> {
                val (audio, subtitles) = readTracks()
                update { reducer.onTracks(it, audio, subtitles) }
            }
            // mpv opened its sound output, and with it made the session one that mixes with other apps' sound: take it back
            // (in the background too: a mixing session has no lock-screen controls).
            "current-ao" -> submit { session.activate() }
            "eof-reached" -> if (value == true) {
                reachEnd(latestPosition)
            } else {
                update { reducer.onProperty(it, name, value) }
                if (value == false) backgroundTime.end() // it sounds again
            }
            else -> update { reducer.onProperty(it, name, value) }
        }
    }

    /**
     * Asks mpv whether it is at the end, which it may not tell of after a skip or seek there ([MpvSkips]), and answers whether it is.
     * [change] is what happened, published in one with the end.
     */
    private fun askForEnd(change: (PlayerState) -> PlayerState = { it }): Boolean {
        if (handle.property("eof-reached") != "yes") return false
        reachEnd(handle.property("time-pos")?.toDoubleOrNull() ?: latestPosition, change)
        return true
    }

    /** It is at the end, and that with its position, which is otherwise published a moment later. */
    private fun reachEnd(position: Double?, change: (PlayerState) -> PlayerState = { it }) {
        latestPosition = position
        positionDirty = false
        update { reducer.onProperty(reducer.onProperty(change(it), "time-pos", position), "eof-reached", true) }
        // Nothing sounds from here on, and the next episode may still be looked up: the app must not be suspended before the
        // answer. Only after the state: an app that is left at this moment finds the end there ([setInBackground]), or is seen as left here.
        if (inBackground) backgroundTime.begin()
    }

    /** Before a seek, on the command thread: mpv may not tell that it is no longer at the end either. */
    private fun leaveEnd() {
        if (current.value.status != PlayerStatus.Ended) return
        update { reducer.onProperty(it, "eof-reached", false) }
        backgroundTime.end()
    }

    /** Position changes reach [state] at most every 250 ms; the latest one is never lost. */
    private fun publishPosition() {
        if (!positionDirty) return
        if ((lastPositionPublish?.elapsedNow() ?: POSITION_INTERVAL) < POSITION_INTERVAL) return
        positionDirty = false
        lastPositionPublish = TimeSource.Monotonic.markNow()
        val position = latestPosition
        update { reducer.onProperty(it, "time-pos", position) }
    }

    private fun readTracks(): Pair<List<Track>, List<Track>> {
        val audio = mutableListOf<Track>()
        val subtitles = mutableListOf<Track>()
        val count = handle.property("track-list/count")?.toIntOrNull() ?: 0
        for (i in 0 until count) {
            fun field(name: String) = handle.property("track-list/$i/$name")
            val type = field("type")
            if (type != "audio" && type != "sub") continue
            val track = Track(
                id = field("id")?.toIntOrNull() ?: continue,
                title = field("title"),
                language = field("lang"),
                codec = field("codec"),
                selected = field("selected") == "yes",
                external = field("external") == "yes",
                streamIndex = externalSubtitleIndex(field("external-filename")),
            )
            if (type == "audio") audio += track else subtitles += track
        }
        return audio to subtitles
    }

    /** Adds the subtitles without waiting: `sub-add` downloads the file, and other commands must not wait behind a slow server. */
    private fun addPendingSubtitles() {
        val subtitles = pendingSubtitles
        pendingSubtitles = emptyList()
        for (s in subtitles) memScoped {
            val args = cArgs(listOf("sub-add", s.uri, "auto", s.title ?: s.language ?: "External", s.language ?: ""))
            val result = mpv_command_async(handle, SUB_ADD_REPLY, args)
            if (result < 0) mpvLog("sub-add failed: ${mpvError(result)}")
        }
    }

    private fun update(transform: (PlayerState) -> PlayerState) {
        reducerLock.lock()
        try {
            current.value = transform(current.value)
        } finally {
            reducerLock.unlock()
        }
    }

    private fun submit(action: () -> Unit) {
        if (released.load()) return
        dispatch_async(commands) { if (!released.load()) action() }
    }

    private fun command(vararg args: String) = memScoped {
        val result = mpv_command(handle, cArgs(args.toList()))
        if (result < 0) mpvLog("${args.first()} failed: ${mpvError(result)}")
    }

    private fun setProperty(name: String, value: String) {
        val result = mpv_set_property_string(handle, name, value)
        if (result < 0) mpvLog("set $name failed: ${mpvError(result)}")
    }

    private fun value(format: Int, data: COpaquePointer?): Any? {
        data ?: return null
        return when (format) {
            MpvConstants.FORMAT_DOUBLE -> data.reinterpret<DoubleVar>().pointed.value
            MpvConstants.FORMAT_FLAG -> data.reinterpret<IntVar>().pointed.value != 0
            MpvConstants.FORMAT_INT64 -> data.reinterpret<LongVar>().pointed.value
            else -> null
        }
    }

    private companion object {
        const val POSITION_INTERVAL_S = 0.25
        val POSITION_INTERVAL = 250.milliseconds
        const val SUB_ADD_REPLY = 1uL

        /** How often a player released in the background looks whether the app is back on screen. */
        const val RETRY_US = 50_000u

        /** A second at most for mpv to idle after a stop. */
        const val IDLE_WAITS = 20

        val OBSERVED = listOf(
            "time-pos" to MpvConstants.FORMAT_DOUBLE,
            "duration" to MpvConstants.FORMAT_DOUBLE,
            "pause" to MpvConstants.FORMAT_FLAG,
            "paused-for-cache" to MpvConstants.FORMAT_FLAG,
            "eof-reached" to MpvConstants.FORMAT_FLAG,
            "volume" to MpvConstants.FORMAT_DOUBLE,
            "mute" to MpvConstants.FORMAT_FLAG,
            "dwidth" to MpvConstants.FORMAT_INT64,
            "dheight" to MpvConstants.FORMAT_INT64,
            "track-list" to MpvConstants.FORMAT_NONE,
            "current-ao" to MpvConstants.FORMAT_NONE,
        )

        fun flag(value: Boolean) = if (value) "yes" else "no"
    }
}

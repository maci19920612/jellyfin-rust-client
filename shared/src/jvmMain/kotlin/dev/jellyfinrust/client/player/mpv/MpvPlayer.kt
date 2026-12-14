package dev.jellyfinrust.client.player.mpv

import com.sun.jna.Pointer
import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.playback.externalSubtitleIndex
import dev.jellyfinrust.client.playback.VideoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The desktop player: one mpv handle, one event thread that turns mpv's events into [state], and
 * one command thread, so no call ever blocks the caller. Frames go through [renderer].
 */
class MpvPlayer(
    private val api: MpvApi,
    options: List<Pair<String, String>> = mpvOptions(),
) : VideoPlayer {
    private val handle: Pointer = run {
        MpvLibraryLoader.useCNumericLocale()
        api.mpv_create() ?: throw MpvUnavailableException("The video player couldn't start.")
    }
    private val reducer = MpvStateReducer()
    private val current = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = current.asStateFlow()
    private val released = AtomicBoolean(false)
    private val commands = Executors.newSingleThreadExecutor { task -> Thread(task, "mpv-commands").apply { isDaemon = true } }

    /** Subtitles to add once the file being opened has loaded. */
    @Volatile
    private var pendingSubtitles: List<ExternalSubtitle> = emptyList()

    // Position throttling; used only on the event thread (declared before it starts).
    private var latestPosition: Double? = null
    private var positionDirty = false
    private var lastPositionPublishNs = 0L

    /** The render context exists before any file plays, as `vo=libmpv` requires. */
    val renderer: SoftwareVideoRenderer = initialize(options)
    private val eventThread = thread(name = "mpv-events", isDaemon = true) { runEvents() }

    private fun initialize(options: List<Pair<String, String>>): SoftwareVideoRenderer = try {
        for ((name, value) in options) {
            val result = api.mpv_set_option_string(handle, name, value)
            // Some options don't exist in every build (osc needs Lua); none of them is essential but vo.
            if (result < 0) log("option $name=$value: ${api.mpv_error_string(result)}")
        }
        api.mpv_request_log_messages(handle, "warn")
        val result = api.mpv_initialize(handle)
        if (result < 0) throw MpvUnavailableException("The video player couldn't start: ${api.mpv_error_string(result)}")
        for ((name, format) in OBSERVED) api.mpv_observe_property(handle, 0, name, format)
        SoftwareVideoRenderer(api, handle)
    } catch (e: Throwable) {
        api.mpv_terminate_destroy(handle)
        throw e
    }

    override fun open(source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long) {
        if (released.get()) return
        update { reducer.onOpen(it, startPositionMs) }
        submit {
            pendingSubtitles = subtitles
            for ((name, value) in fileOptions(startPositionMs)) setProperty(name, value)
            command(
                "loadfile",
                when (source) {
                    is PlaybackSource.Local -> source.path
                    is PlaybackSource.Remote -> source.url
                },
            )
        }
    }

    override fun setPaused(paused: Boolean) = submit { setProperty("pause", flag(paused)) }

    override fun seekTo(ms: Long) = submit { command("seek", mpvSeconds(ms.coerceAtLeast(0)), "absolute") }

    override fun seekBy(deltaMs: Long) = submit { command("seek", mpvSeconds(deltaMs), "relative") }

    override fun setVolume(percent: Int) = submit { setProperty("volume", percent.coerceIn(0, 100).toString()) }

    override fun setMuted(muted: Boolean) = submit { setProperty("mute", flag(muted)) }

    override fun selectAudio(id: Int) = submit { setProperty("aid", id.toString()) }

    override fun selectSubtitle(id: Int?) = submit { setProperty("sid", id?.toString() ?: "no") }

    override fun stop() = submit { command("stop") }

    /**
     * Stops rendering, ends the command and event threads and destroys the handle. The handle is
     * destroyed only once no thread can use it any more, however long that takes; call it off the
     * UI thread.
     */
    override fun release() {
        if (!released.compareAndSet(false, true)) return
        commands.shutdownNow()
        while (!commands.awaitTermination(WAIT_STEP_MS, TimeUnit.MILLISECONDS)) log("waiting for a command to finish")
        renderer.release()
        while (eventThread.isAlive) {
            api.mpv_wakeup(handle)
            eventThread.join(WAIT_STEP_MS)
        }
        api.mpv_terminate_destroy(handle)
    }

    private fun runEvents() {
        while (!released.get()) {
            val event = MpvEvent(api.mpv_wait_event(handle, if (positionDirty) POSITION_INTERVAL_S else -1.0))
            when (event.event_id) {
                MpvConstants.EVENT_SHUTDOWN -> return
                MpvConstants.EVENT_LOG_MESSAGE -> event.data?.let { logMessage(MpvEventLogMessage(it)) }
                MpvConstants.EVENT_COMMAND_REPLY -> if (event.error < 0) log("sub-add failed: ${api.mpv_error_string(event.error)}")
                MpvConstants.EVENT_START_FILE -> update { reducer.onStartFile(it) }
                MpvConstants.EVENT_FILE_LOADED -> {
                    update { reducer.onFileLoaded(it) }
                    addPendingSubtitles()
                }
                MpvConstants.EVENT_END_FILE -> event.data?.let { data ->
                    val end = MpvEventEndFile(data)
                    update { reducer.onEndFile(it, end.reason, end.error) }
                }
                MpvConstants.EVENT_PROPERTY_CHANGE -> event.data?.let { onPropertyChange(MpvEventProperty(it)) }
            }
            publishPosition()
        }
    }

    private fun onPropertyChange(property: MpvEventProperty) {
        val value = property.value()
        when (property.name) {
            "time-pos" -> {
                latestPosition = value as? Double
                positionDirty = true
            }
            "track-list" -> {
                val (audio, subtitles) = readTracks()
                update { reducer.onTracks(it, audio, subtitles) }
            }
            else -> update { reducer.onProperty(it, property.name, value) }
        }
    }

    /** Position changes reach [state] at most every 250 ms; the latest one is never lost. */
    private fun publishPosition() {
        if (!positionDirty) return
        val now = System.nanoTime()
        if (now - lastPositionPublishNs < POSITION_INTERVAL_NS) return
        positionDirty = false
        lastPositionPublishNs = now
        val position = latestPosition
        update { reducer.onProperty(it, "time-pos", position) }
    }

    private fun readTracks(): Pair<List<Track>, List<Track>> {
        val audio = mutableListOf<Track>()
        val subtitles = mutableListOf<Track>()
        val count = property("track-list/count")?.toIntOrNull() ?: 0
        for (i in 0 until count) {
            val type = property("track-list/$i/type")
            if (type != "audio" && type != "sub") continue
            val id = property("track-list/$i/id")?.toIntOrNull() ?: continue
            val track = Track(
                id = id,
                title = property("track-list/$i/title"),
                language = property("track-list/$i/lang"),
                codec = property("track-list/$i/codec"),
                selected = property("track-list/$i/selected") == "yes",
                external = property("track-list/$i/external") == "yes",
                streamIndex = externalSubtitleIndex(property("track-list/$i/external-filename")),
            )
            if (type == "audio") audio += track else subtitles += track
        }
        return audio to subtitles
    }

    /**
     * Adds the subtitles without waiting: `sub-add` downloads the file, and pause, seek or closing
     * must not wait behind a slow server. mpv aborts any still running when the handle is destroyed.
     */
    private fun addPendingSubtitles() {
        val subtitles = pendingSubtitles
        pendingSubtitles = emptyList()
        for (s in subtitles) {
            val args = arrayOf<String?>("sub-add", s.uri, "cached", s.title ?: s.language ?: "External", s.language ?: "", null)
            val result = api.mpv_command_async(handle, SUB_ADD_REPLY, args)
            if (result < 0) log("sub-add failed: ${api.mpv_error_string(result)}")
        }
    }

    private fun update(transform: (PlayerState) -> PlayerState) {
        synchronized(reducer) { current.value = transform(current.value) }
    }

    private fun submit(action: () -> Unit) {
        if (released.get()) return
        try {
            commands.execute { if (!released.get()) action() }
        } catch (_: RejectedExecutionException) {
            // Released meanwhile.
        }
    }

    private fun command(vararg args: String) {
        val result = api.mpv_command(handle, arrayOf(*args, null))
        if (result < 0) log("${args.first()} failed: ${api.mpv_error_string(result)}")
    }

    private fun setProperty(name: String, value: String) {
        val result = api.mpv_set_property_string(handle, name, value)
        if (result < 0) log("set $name failed: ${api.mpv_error_string(result)}")
    }

    private fun property(name: String): String? = api.getPropertyString(handle, name)

    private fun MpvEventProperty.value(): Any? {
        val data = data ?: return null
        return when (format) {
            MpvConstants.FORMAT_DOUBLE -> data.getDouble(0)
            MpvConstants.FORMAT_FLAG -> data.getInt(0) != 0
            MpvConstants.FORMAT_INT64 -> data.getLong(0)
            MpvConstants.FORMAT_STRING -> data.getPointer(0)?.getString(0, "UTF-8")
            else -> null
        }
    }

    private fun logMessage(message: MpvEventLogMessage) {
        log("[${message.prefix}] ${message.level}: ${message.text?.trimEnd()}")
    }

    private fun log(message: String) {
        System.err.println("mpv: ${withoutTokens(message)}") // mpv's messages may quote a URL with its ApiKey
    }

    private companion object {
        const val POSITION_INTERVAL_S = 0.25
        const val POSITION_INTERVAL_NS = 250_000_000L
        const val WAIT_STEP_MS = 500L
        const val SUB_ADD_REPLY = 1L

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
        )

        fun flag(value: Boolean) = if (value) "yes" else "no"
    }
}

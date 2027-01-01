package dev.jellyfinrust.client.player.exo

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.CaptioningManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import dev.jellyfinrust.client.platform.AppVisibility
import dev.jellyfinrust.client.playback.CueAnchor
import dev.jellyfinrust.client.playback.CuePlace
import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.playback.exoStatus
import dev.jellyfinrust.client.playback.exoWaitsForSound
import dev.jellyfinrust.client.playback.externalTrackId
import dev.jellyfinrust.client.playback.isDecodeFailureCode
import dev.jellyfinrust.client.playback.externalTrackIndex
import dev.jellyfinrust.client.playback.isExternalTrack
import dev.jellyfinrust.client.playback.liftCues
import dev.jellyfinrust.client.playback.subtitleMimeType
import dev.jellyfinrust.client.playback.videoBufferBytes
import dev.jellyfinrust.client.playback.videoWithoutDecoder
import dev.jellyfinrust.client.playback.wrappedLines
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import kotlin.math.roundToInt

/**
 * The Android player: Media3's ExoPlayer, bundled in the APK, decoding with the device's
 * hardware codecs. ExoPlayer lives on the main thread, so every call is posted there and
 * returns at once, as [VideoPlayer] asks.
 *
 * It can play on when the app is left or the screen goes off (kept alive by the playback service, and
 * awake by ExoPlayer's own wake lock), without the picture meanwhile: see [setInBackground].
 */
class ExoVideoPlayer(context: Context, private val visibility: AppVisibility) : VideoPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val current = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = current.asStateFlow()

    /** Media3 shows no cue of a side-loaded subtitle after a seek inside the stream (seen on the tablet). */
    override val losesSideloadedCuesOnSeek: Boolean get() = true

    /** Read only on the main thread; null once released. */
    internal var exo: ExoPlayer? = null
        private set
    private var opened = false

    /** The file playing comes from the server (a download plays whatever its decoders give). */
    private var streamed = false
    private var loaded = false
    private var volume = 100
    private var muted = false

    /** The app can't be seen, or only the sound is wanted: the video track is off; only on the main thread. */
    private var inBackground = false
    private var soundOnly = false
    private var videoOff = false
    @OptIn(UnstableApi::class)
    private var loadControl: HeapCappedLoadControl? = null

    /** Ends the watch on [visibility]; only on the main thread. */
    private var stopWatching: (() -> Unit)? = null

    /** Audio and subtitle tracks by the ids handed out in [state]. */
    private var audio: List<Pair<Tracks.Group, Int>> = emptyList()
    private var text: List<Pair<Tracks.Group, Int>> = emptyList()

    /** How far the subtitles are raised, and the view showing them while there is one; only on the main thread. */
    private var lift = 0f
    @OptIn(UnstableApi::class)
    private var subtitleView: SubtitleView? = null
    private val cueListener = object : Player.Listener {
        override fun onCues(cueGroup: CueGroup) = showCues()
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish()

        @OptIn(UnstableApi::class)
        override fun onTracksChanged(tracks: Tracks) {
            // A video no decoder takes plays as sound alone, without an error: the same as a decode failure to the user (and the sound is stopped).
            val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }
            // By what the decoders take, not by what is selected: the video is off in the background, and that says nothing of them.
            if (videoWithoutDecoder(streamed, video.size, videoDecodable = video.any { it.isSupported(true) })) {
                current.update { it.copy(status = PlayerStatus.Error, error = "Playback failed: no decoder for the video", decodeFailure = true) }
                exo?.stop()
                return
            }
            audio = trackRefs(tracks, C.TRACK_TYPE_AUDIO)
            text = trackRefs(tracks, C.TRACK_TYPE_TEXT)
            publish()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) = publish()

        override fun onPlayerError(error: PlaybackException) {
            current.update { it.copy(status = PlayerStatus.Error, error = errorText(error), decodeFailure = isDecodeFailureCode(error.errorCode)) }
        }
    }

    /** Position updates while playing, as mpv's time-pos events give on desktop. */
    private val tick = object : Runnable {
        override fun run() {
            publish()
            if (exo?.isPlaying == true) main.postDelayed(this, TICK_MS)
        }
    }

    init {
        main.post {
            val app = context.applicationContext
            val memoryClass = (app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass
            // Every Media3 default stays (streams and local files differ); only the buffer's size is capped to the heap.
            val loadControl = HeapCappedLoadControl(memoryClass).also { this.loadControl = it }
            exo = ExoPlayer.Builder(app).setLoadControl(loadControl).build().apply {
                setAudioAttributes(
                    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                    true, // pause for calls and other apps, as a video player should
                )
                setHandleAudioBecomingNoisy(true)
                addListener(listener)
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        main.removeCallbacks(tick)
                        if (isPlaying) main.post(tick)
                    }
                })
            }
            // Where the app is now, and from now on: a player made while the app is away starts without its picture too.
            stopWatching = visibility.observe { visible -> setInBackground(!visible) }
        }
    }

    @OptIn(UnstableApi::class)
    private fun errorText(error: PlaybackException): String {
        val status = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return when (status) {
            null -> "Playback failed: ${error.errorCodeName}"
            503 -> "The server can't start another stream right now (its transcode limit is reached)."
            else -> "Playback failed: the server answered $status"
        }
    }

    private fun onMain(block: ExoPlayer.() -> Unit) {
        main.post { exo?.block() }
    }

    override fun open(source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long) = onMain {
        val uri = when (source) {
            is PlaybackSource.Local -> Uri.fromFile(File(source.path))
            is PlaybackSource.Remote -> Uri.parse(source.url)
        }
        val sideloaded = subtitles.mapIndexedNotNull { i, sub ->
            val mime = subtitleMimeType(sub.uri) ?: return@mapIndexedNotNull null
            val subUri = if (sub.uri.contains("://")) Uri.parse(sub.uri) else Uri.fromFile(File(sub.uri))
            MediaItem.SubtitleConfiguration.Builder(subUri)
                .setId(externalTrackId(sub.index, i))
                .setMimeType(mime)
                .setLanguage(sub.language)
                .setLabel(sub.title)
                .build()
        }
        // Each file picks its own tracks: a choice made on the last one doesn't carry over. Subtitles
        // start off, as in the web; the player model turns on the one the preferences ask for.
        trackSelectionParameters = trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        opened = true
        streamed = source is PlaybackSource.Remote
        sizeBuffer()
        // The screen may be off while this plays: the processor stays awake, and for a stream the Wi-Fi too.
        setWakeMode(if (streamed) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
        loaded = false
        // The last file's tracks are gone: the new file's are not known until it loads.
        audio = emptyList()
        text = emptyList()
        current.update { it.copy(status = PlayerStatus.Loading, error = null, audioTracks = emptyList(), subtitleTracks = emptyList()) }
        setMediaItem(MediaItem.Builder().setUri(uri).setSubtitleConfigurations(sideloaded).build(), startPositionMs)
        prepare()
        playWhenReady = true
    }

    override fun setPaused(paused: Boolean) = onMain { playWhenReady = !paused }

    override fun seekTo(ms: Long) = onMain { seekTo(ms.coerceAtLeast(0)) }

    override fun seekBy(deltaMs: Long) = onMain {
        val target = currentPosition + deltaMs
        seekTo(if (duration > 0) target.coerceIn(0, duration) else target.coerceAtLeast(0))
    }

    override fun setVolume(percent: Int) = onMain {
        this@ExoVideoPlayer.volume = percent.coerceIn(0, 100)
        applyVolume()
    }

    override fun setMuted(muted: Boolean) = onMain {
        this@ExoVideoPlayer.muted = muted
        applyVolume()
    }

    private fun ExoPlayer.applyVolume() {
        volume = if (muted) 0f else this@ExoVideoPlayer.volume / 100f
        publish()
    }

    override fun selectAudio(id: Int) = onMain {
        val (group, index) = audio.getOrNull(id) ?: return@onMain
        trackSelectionParameters = trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
    }

    override fun selectSubtitle(id: Int?) = onMain {
        val ref = id?.let { text.getOrNull(it) }
        trackSelectionParameters = trackSelectionParameters.buildUpon().apply {
            if (ref == null) {
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                setOverrideForType(TrackSelectionOverride(ref.first.mediaTrackGroup, ref.second))
            }
        }.build()
    }

    /**
     * The app left the screen ([background]) or is back on it; on the main thread. Without a screen
     * nobody sees the picture, and Media3 would go on decoding it into a stand-in surface (a fifth
     * of this tablet's processor): the video track is switched off meanwhile and the sound plays on
     * alone. Back on screen the track is switched on again, and Media3 starts the picture at the
     * playing position.
     */
    private fun setInBackground(background: Boolean) {
        inBackground = background
        switchVideo()
    }

    override fun setSoundOnly(enabled: Boolean) = onMain {
        soundOnly = enabled
        switchVideo()
    }

    @OptIn(UnstableApi::class)
    private fun sizeBuffer() {
        loadControl?.switchedOffVideoBytes = when {
            !videoOff -> 0
            streamed -> DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE
            else -> DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE_FOR_LOCAL_PLAYBACK
        }
    }

    private fun switchVideo() {
        val player = exo ?: return
        val off = inBackground || soundOnly
        if (videoOff == off) return
        videoOff = off
        sizeBuffer() // before the switch, which makes Media3 ask for the size
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, off).build()
    }

    override fun setSubtitleLift(lift: Float) = onMain {
        if (lift == this@ExoVideoPlayer.lift) return@onMain
        this@ExoVideoPlayer.lift = lift
        showCues()
    }

    /** Shows the picture and the subtitles in [view]; on the main thread. */
    @OptIn(UnstableApi::class)
    fun attach(view: PlayerView) {
        val player = exo ?: return
        view.player = player
        subtitleView = view.subtitleView
        // After the view's own listener, which shows the cues as they are: the raised ones replace those before anything is drawn.
        // Removed first, as one still there from an older view would keep its place before this view's listener.
        player.removeListener(cueListener)
        player.addListener(cueListener)
        showCues()
    }

    @OptIn(UnstableApi::class)
    fun detach(view: PlayerView) {
        // The view of an activity made again may be attached before the old one goes.
        if (subtitleView === view.subtitleView) {
            exo?.removeListener(cueListener)
            subtitleView = null
        }
        view.player = null
    }

    /** Moves the cues at the bottom and no others. The view's own padding would move the positioned ones too, and shrink the text. */
    @OptIn(UnstableApi::class)
    private fun showCues() {
        val view = subtitleView ?: return
        val cues = exo?.currentCues?.cues ?: return
        val captions = view.context.getSystemService(CaptioningManager::class.java)
        val fontScale = if (captions?.isEnabled == true) captions.fontScale else 1f // as the view sizes its text
        val textSize = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * fontScale
        val charsPerWidth = view.width / (view.height * textSize * CHAR_WIDTH).coerceAtLeast(1f)
        val bottoms = liftCues(cues.map { cuePlace(it, charsPerWidth) }, lift, textSize * LINE_SPACING)
        view.setCues(
            cues.mapIndexed { i, cue ->
                bottoms[i]?.let { cue.buildUpon().setLine(it, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build() } ?: cue
            },
        )
    }

    @OptIn(UnstableApi::class)
    private fun cuePlace(cue: Cue, charsPerWidth: Float) = CuePlace(
        line = cue.line.takeIf { it != Cue.DIMEN_UNSET },
        lineIsNumber = cue.lineType == Cue.LINE_TYPE_NUMBER,
        lineAnchor = when (cue.lineAnchor) {
            Cue.ANCHOR_TYPE_START -> CueAnchor.Start
            Cue.ANCHOR_TYPE_MIDDLE -> CueAnchor.Middle
            Cue.ANCHOR_TYPE_END -> CueAnchor.End
            else -> null
        },
        position = cue.position.takeIf { it != Cue.DIMEN_UNSET },
        sized = cue.size != Cue.DIMEN_UNSET,
        vertical = cue.verticalType != Cue.TYPE_UNSET,
        imageHeight = if (cue.bitmap == null) null else cue.bitmapHeight.takeIf { it != Cue.DIMEN_UNSET } ?: 1f,
        textLines = wrappedLines(cue.text?.toString().orEmpty(), (charsPerWidth * if (cue.size != Cue.DIMEN_UNSET) cue.size else 1f).toInt()),
    )

    override fun stop() = onMain {
        stop()
        opened = false
        publish()
    }

    override fun release() {
        main.post {
            main.removeCallbacks(tick)
            stopWatching?.invoke()
            stopWatching = null
            exo?.release()
            exo = null
        }
    }

    private fun trackRefs(tracks: Tracks, type: Int): List<Pair<Tracks.Group, Int>> =
        tracks.groups.filter { it.type == type }.flatMap { group -> (0 until group.length).filter(group::isTrackSupported).map { group to it } }

    private fun publish() {
        val player = exo ?: return
        if (current.value.status == PlayerStatus.Error) return
        if (player.playbackState == Player.STATE_READY) loaded = true
        fun list(refs: List<Pair<Tracks.Group, Int>>) = refs.mapIndexed { id, (group, index) ->
            val format = group.getTrackFormat(index)
            Track(
                id = id,
                title = format.label,
                language = format.language,
                codec = format.codecs ?: format.sampleMimeType?.substringAfter('/'),
                selected = group.isTrackSelected(index),
                external = isExternalTrack(format.id),
                streamIndex = externalTrackIndex(format.id),
            )
        }
        current.value = PlayerState(
            status = exoStatus(player.playbackState, player.playWhenReady, opened, loaded),
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0,
            volume = volume,
            muted = muted,
            audioTracks = list(audio),
            subtitleTracks = list(text),
            videoWidth = (player.videoSize.width * player.videoSize.pixelWidthHeightRatio).roundToInt(), // as shown
            videoHeight = player.videoSize.height,
            waitsForSound = exoWaitsForSound(player.playbackState, player.playWhenReady, player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE),
        )
    }

    private companion object {
        const val TICK_MS = 500L

        /** The height of a line of the subtitle view's text, in text sizes. */
        const val LINE_SPACING = 1.33f

        /** The width of a character of it, in text sizes: rather too wide, so that text which may wrap counts as wrapped. */
        const val CHAR_WIDTH = 0.6f
    }
}

/**
 * Media3's own load control, with the target buffer size capped by [videoBufferBytes]. What was played is kept back to the last
 * key frame, so that the picture can be switched on again inside the buffer: without it Media3 drops everything, the sound too,
 * and asks the server for the stream again. That part counts towards the size, and Media3 drops it when it leaves no room to load.
 */
@OptIn(UnstableApi::class)
private class HeapCappedLoadControl(private val memoryClassMb: Int) : DefaultLoadControl() {
    /** Media3's own size for the video while its track is off, else 0: it is loaded all the same, and the size for sound alone has no room for it. */
    @Volatile
    var switchedOffVideoBytes = 0

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = true

    override fun calculateTargetBufferBytes(parameters: LoadControl.Parameters, trackSelectionArray: Array<out ExoTrackSelection?>): Int =
        videoBufferBytes(super.calculateTargetBufferBytes(parameters, trackSelectionArray) + switchedOffVideoBytes, memoryClassMb)
}

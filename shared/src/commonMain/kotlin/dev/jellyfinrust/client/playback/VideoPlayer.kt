package dev.jellyfinrust.client.playback

import kotlinx.coroutines.flow.StateFlow

/**
 * What to play: a downloaded file, or the server's stream. A stream's URL carries the token
 * itself ([dev.jellyfinrust.client.api.ApiUrls.withApiKey]), so players are given no headers.
 */
sealed interface PlaybackSource {
    data class Local(val path: String) : PlaybackSource
    data class Remote(val url: String) : PlaybackSource
}

/** A subtitle file next to the video (a server URL with the token, or a local path). */
data class ExternalSubtitle(
    val uri: String,
    val title: String?,
    val language: String?,
    /** The server's stream index of the file, which names the player's track for it in the menu. */
    val index: Int? = null,
)

enum class PlayerStatus { Idle, Loading, Playing, Paused, Buffering, Ended, Error }

/** An audio or subtitle track as the player numbers it. */
data class Track(
    val id: Int,
    val title: String?,
    val language: String?,
    val codec: String?,
    val selected: Boolean,
    val external: Boolean,
    /** For an external subtitle, the server's stream index it was added for (see [ExternalSubtitle.index]). */
    val streamIndex: Int? = null,
) {
    fun label(): String = title ?: language ?: "Track $id"
}

data class PlayerState(
    val status: PlayerStatus = PlayerStatus.Idle,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volume: Int = 100,
    val muted: Boolean = false,
    val audioTracks: List<Track> = emptyList(),
    val subtitleTracks: List<Track> = emptyList(),
    val error: String? = null,
    /** The error is the device failing to decode (or to start a decoder for) what it was given: another form of the same file may play. */
    val decodeFailure: Boolean = false,
    /** The picture's display size in pixels; 0 until known. */
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    /**
     * The player is set to play ([status] is [PlayerStatus.Playing]) and makes no sound for now, because something else has
     * the device's sound for a moment (a phone call): the position stands still, and it plays on by itself when the sound is back.
     */
    val waitsForSound: Boolean = false,
) {
    /** It plays, and the position moves. */
    val advances: Boolean get() = status == PlayerStatus.Playing && !waitsForSound
}

/**
 * A video player on one platform. Every call returns at once (work happens on the player's own
 * threads); [state] reports the outcome. After [release] the player ignores every call.
 */
interface VideoPlayer {
    val state: StateFlow<PlayerState>

    /** After a seek inside a stream the player no longer shows a side-loaded subtitle's cue (Media3 does this), so a transcode with a subtitle on is started afresh to seek. */
    val losesSideloadedCuesOnSeek: Boolean get() = false

    /**
     * What stops in the middle may be reported as ended (mpv): a stream whose connection is lost for good, or, on iOS, a file
     * without sound when the app leaves the screen, where its picture is switched off.
     */
    val endsWhenCutOff: Boolean get() = false

    fun open(source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long)
    fun setPaused(paused: Boolean)

    /**
     * Pauses for good: the user skipped what is left, which counts as the end, and what follows may still be looked up. In the
     * background the app must go on until then, as at a real end (iOS would suspend it). A seek, a play or another file ends it.
     */
    fun pauseAtEnd() = setPaused(true)
    fun seekTo(ms: Long)
    fun seekBy(deltaMs: Long)

    /** Clamped to 0..100. */
    fun setVolume(percent: Int)
    fun setMuted(muted: Boolean)
    fun selectAudio(id: Int)

    /** `null` turns subtitles off. */
    fun selectSubtitle(id: Int?)

    /**
     * Raises the subtitles at the bottom of the picture by [lift], a part (0..1) of its height, so the controls don't cover them
     * (see [subtitleLift]); 0 puts them back. Those with a place of their own, as signs in ASS files, stay.
     */
    fun setSubtitleLift(lift: Float)
    fun stop()
    fun release()
}

package dev.jellyfinrust.client.playback

import kotlinx.coroutines.flow.StateFlow

/** What to play: a downloaded file, or the server's stream with the headers it needs. */
sealed interface PlaybackSource {
    data class Local(val path: String) : PlaybackSource
    data class Remote(val url: String, val headers: Map<String, String>) : PlaybackSource
}

/**
 * A subtitle file next to the video (a server URL or a local path). [content] is the file itself,
 * already downloaded, when the player must not fetch [uri]: it would have to send the token to the
 * video's redirect target too (see [SameOriginRedirects]).
 */
data class ExternalSubtitle(val uri: String, val title: String?, val language: String?, val content: ByteArray? = null)

enum class PlayerStatus { Idle, Loading, Playing, Paused, Buffering, Ended, Error }

/** An audio or subtitle track as the player numbers it. */
data class Track(
    val id: Int,
    val title: String?,
    val language: String?,
    val codec: String?,
    val selected: Boolean,
    val external: Boolean,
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
    /** The picture's display size in pixels; 0 until known. */
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
)

/**
 * A video player on one platform. Every call returns at once (work happens on the player's own
 * threads); [state] reports the outcome. After [release] the player ignores every call.
 */
interface VideoPlayer {
    val state: StateFlow<PlayerState>

    fun open(source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long)
    fun setPaused(paused: Boolean)
    fun seekTo(ms: Long)
    fun seekBy(deltaMs: Long)

    /** Clamped to 0..100. */
    fun setVolume(percent: Int)
    fun setMuted(muted: Boolean)
    fun selectAudio(id: Int)

    /** `null` turns subtitles off. */
    fun selectSubtitle(id: Int?)
    fun stop()
    fun release()
}

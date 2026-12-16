package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Turns mpv's events and property changes into [PlayerState]. It remembers the raw flags (paused,
 * buffering, at the end), because the status depends on all of them. Not thread-safe.
 */
class MpvStateReducer {
    private enum class Phase { Idle, Loading, Loaded, Finished, Failed }

    private var phase = Phase.Idle
    private var paused = false
    private var buffering = false
    private var atEnd = false

    /** Until mpv reports a position, the position is where playback will start. */
    fun onOpen(state: PlayerState, startPositionMs: Long = 0): PlayerState {
        phase = Phase.Loading
        atEnd = false
        buffering = false
        return state.copy(
            status = status(), positionMs = startPositionMs.coerceAtLeast(0), durationMs = 0, error = null,
            audioTracks = emptyList(), subtitleTracks = emptyList(),
        )
    }

    fun onStartFile(state: PlayerState): PlayerState {
        phase = Phase.Loading
        atEnd = false
        return state.copy(status = status(), error = null)
    }

    fun onFileLoaded(state: PlayerState): PlayerState {
        phase = Phase.Loaded
        return state.copy(status = status())
    }

    fun onEndFile(state: PlayerState, reason: Int, error: Int): PlayerState = when (reason) {
        MpvConstants.END_FILE_REASON_EOF -> {
            phase = Phase.Finished
            state.copy(status = status())
        }
        MpvConstants.END_FILE_REASON_ERROR -> {
            phase = Phase.Failed
            state.copy(status = status(), error = "Couldn't play this file.")
        }
        else -> {
            phase = Phase.Idle
            state.copy(status = status())
        }
    }

    fun onProperty(state: PlayerState, name: String, value: Any?): PlayerState = when (name) {
        "time-pos" -> (value as? Number)?.let { state.copy(positionMs = (it.toDouble() * 1000).roundToLong().coerceAtLeast(0)) } ?: state
        "duration" -> state.copy(durationMs = ((value as? Number)?.toDouble() ?: 0.0).times(1000).roundToLong())
        "pause" -> {
            paused = value == true
            state.copy(status = status())
        }
        "paused-for-cache" -> {
            buffering = value == true
            state.copy(status = status())
        }
        "eof-reached" -> {
            atEnd = value == true
            state.copy(status = status())
        }
        "volume" -> (value as? Number)?.let { state.copy(volume = it.toDouble().roundToInt().coerceIn(0, 100)) } ?: state
        "mute" -> state.copy(muted = value == true)
        "dwidth" -> state.copy(videoWidth = (value as? Number)?.toInt() ?: 0)
        "dheight" -> state.copy(videoHeight = (value as? Number)?.toInt() ?: 0)
        else -> state
    }

    fun onTracks(state: PlayerState, audio: List<Track>, subtitles: List<Track>): PlayerState =
        state.copy(audioTracks = audio, subtitleTracks = subtitles)

    private fun status(): PlayerStatus = when (phase) {
        Phase.Idle -> PlayerStatus.Idle
        Phase.Loading -> PlayerStatus.Loading
        Phase.Failed -> PlayerStatus.Error
        Phase.Finished -> PlayerStatus.Ended
        Phase.Loaded -> when {
            atEnd -> PlayerStatus.Ended
            paused -> PlayerStatus.Paused
            buffering -> PlayerStatus.Buffering
            else -> PlayerStatus.Playing
        }
    }
}

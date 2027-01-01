package dev.jellyfinrust.client.testing

import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.VideoPlayer
import kotlinx.coroutines.flow.MutableStateFlow

/** A player that records what it's asked to do; tests drive its [state]. [release] can be made slow. */
class FakeVideoPlayer(private val releaseDelayMs: Long = 0, override val losesSideloadedCuesOnSeek: Boolean = false, override val endsWhenCutOff: Boolean = false) : VideoPlayer {
    override val state = MutableStateFlow(PlayerState())
    val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
    var opened: Triple<PlaybackSource, List<ExternalSubtitle>, Long>? = null
    @Volatile
    var released = false

    /** What the player publishes when stopped (Media3 goes idle and keeps the timeline it had); null: nothing. */
    var stopState: PlayerState? = null

    override fun open(source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long) {
        opened = Triple(source, subtitles, startPositionMs)
        calls += "open"
    }

    override fun setPaused(paused: Boolean) { calls += "pause=$paused" }
    override fun seekTo(ms: Long) { calls += "seekTo=$ms" }
    override fun seekBy(deltaMs: Long) { calls += "seekBy=$deltaMs" }
    override fun setVolume(percent: Int) { calls += "volume=$percent" }
    override fun setMuted(muted: Boolean) { calls += "muted=$muted" }
    override fun selectAudio(id: Int) { calls += "audio=$id" }
    override fun selectSubtitle(id: Int?) { calls += "subtitle=$id" }
    /** Not among [calls]: the screen sets it by itself. */
    @Volatile
    var raisedBy = 0f

    override fun setSubtitleLift(lift: Float) { raisedBy = lift }
    override fun setSoundOnly(enabled: Boolean) { calls += "soundOnly=$enabled" }
    override fun stop() { calls += "stop"; stopState?.let { state.value = it } }
    override fun release() {
        if (releaseDelayMs > 0) Thread.sleep(releaseDelayMs)
        released = true
    }
}

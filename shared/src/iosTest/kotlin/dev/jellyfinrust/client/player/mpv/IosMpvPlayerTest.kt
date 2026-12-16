package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSTemporaryDirectory
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.posix.getenv
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Plays the 2 s test clip on the simulator through the bundled libmpv, without sound and with no view. */
@OptIn(ExperimentalForeignApi::class)
class IosMpvPlayerTest {
    private val clip = getenv("JFR_TEST_CLIP")?.toKString() ?: error("JFR_TEST_CLIP isn't set")
    private var player: IosMpvPlayer? = null

    private fun newPlayer() = IosMpvPlayer(mpvOptions(hwdec = "no") + ("ao" to "null")).also { player = it }

    @AfterTest
    fun release() {
        player?.release()
    }

    private suspend fun IosMpvPlayer.awaitState(timeoutMs: Long = 10_000, predicate: (PlayerState) -> Boolean): PlayerState =
        withTimeout(timeoutMs) { state.first(predicate) }

    @Test
    fun playsToTheEnd() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing }
        val ended = p.awaitState { it.status == PlayerStatus.Ended }
        assertEquals(2_000.0, ended.durationMs.toDouble(), 100.0)
        assertEquals(64 to 36, ended.videoWidth to ended.videoHeight)
        assertEquals(1, ended.audioTracks.size)
    }

    @Test
    fun startsAtTheGivenPositionPausesSeeksAndSetsTheVolume() = runBlocking<Unit> {
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(clip), emptyList(), 1_000)
        val paused = p.awaitState { it.status == PlayerStatus.Paused && it.positionMs >= 900 }
        assertTrue(paused.positionMs in 900..1_100, "position ${paused.positionMs}")
        p.seekTo(250)
        p.awaitState { it.positionMs in 200..300 }
        p.seekTo(1_000)
        p.awaitState { it.positionMs in 900..1_100 }
        p.seekBy(-10_000) // relative seeks land on a key frame: the clip's only one is its first
        p.awaitState { it.positionMs == 0L }
        p.setVolume(40)
        p.awaitState { it.volume == 40 }
        p.setMuted(true)
        p.awaitState { it.muted }
    }

    @Test
    fun addsExternalSubtitlesAndSelectsThem() = runBlocking<Unit> {
        val srt = Path(NSTemporaryDirectory(), "7.srt") // named like a download's file: its stream index
        SystemFileSystem.sink(srt).buffered().use { it.writeString("1\n00:00:00,000 --> 00:00:02,000\nHello\n") }
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(clip), listOf(ExternalSubtitle(srt.toString(), "English (srt)", "eng", index = 7)), 0)
        val track = p.awaitState { it.subtitleTracks.isNotEmpty() }.subtitleTracks.single()
        assertEquals("English (srt)", track.title)
        assertEquals("eng", track.language)
        assertEquals(7, track.streamIndex)
        assertTrue(track.external && !track.selected, "external, and off at the start")
        p.selectSubtitle(track.id)
        p.awaitState { s -> s.subtitleTracks.any { it.selected } }
        p.selectSubtitle(null)
        p.awaitState { s -> s.subtitleTracks.none { it.selected } }
    }

    @Test
    fun missingFileIsAnErrorAndTheNextFileStillPlays() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local("/does/not/exist.mkv"), emptyList(), 0)
        assertEquals("Couldn't play this file.", p.awaitState { it.status == PlayerStatus.Error }.error)
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        assertEquals(null, p.awaitState { it.status == PlayerStatus.Playing }.error)
    }

    @Test
    fun leavingTheAppPauses() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing }
        NSNotificationCenter.defaultCenter.postNotificationName(UIApplicationDidEnterBackgroundNotification, null)
        p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Paused }
    }

    @Test
    fun releaseIsIdempotentAndLaterCallsAreIgnored() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing }
        p.release()
        p.release()
        p.setPaused(true)
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
    }
}

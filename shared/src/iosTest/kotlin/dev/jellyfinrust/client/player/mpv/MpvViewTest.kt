package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.CoreGraphics.CGRectMake
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class MpvViewTest {
    @Test
    fun drawsAtTheViewsSizeAndFollowsIt() = runBlocking<Unit> {
        val player = IosMpvPlayer(iosMpvOptions(simulator = true))
        val view = MpvView(player.renderer)
        view.contentScaleFactor = 2.0
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        assertEquals(400 to 200, player.renderer.drawSize)
        player.setPaused(true)
        player.open(PlaybackSource.Local(getenv("JFR_TEST_CLIP")!!.toKString()), emptyList(), 0)
        withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Paused && it.videoWidth > 0 } }
        val before = player.renderer.framesDrawn
        view.setFrame(CGRectMake(0.0, 0.0, 100.0, 200.0)) // rotated while paused
        view.layoutSubviews()
        assertEquals(200 to 400, player.renderer.drawSize)
        assertEquals(true, player.renderer.framesDrawn > before, "the paused picture is drawn again")
        view.detach()
        assertEquals(0 to 0, player.renderer.drawSize)
        player.release()
        view.detach() // the view may go after the player
    }

    @Test
    fun drawsNothingInTheBackgroundAndEverythingAgainAfterIt() = runBlocking<Unit> {
        val player = IosMpvPlayer(iosMpvOptions(simulator = true))
        val view = MpvView(player.renderer)
        view.contentScaleFactor = 1.0
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        player.setPaused(true)
        player.open(PlaybackSource.Local(getenv("JFR_TEST_CLIP")!!.toKString()), emptyList(), 0)
        withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Paused && it.videoWidth > 0 } }
        delay(500)
        player.renderer.setInBackground(true)
        val before = player.renderer.framesDrawn
        player.seekTo(1_000)
        view.setFrame(CGRectMake(0.0, 0.0, 100.0, 200.0)) // iOS lays views out for the app switcher's pictures
        view.layoutSubviews()
        delay(500)
        assertEquals(before, player.renderer.framesDrawn)
        player.renderer.setInBackground(false)
        assertTrue(player.renderer.framesDrawn > before)
        assertEquals(100 to 200, player.renderer.drawSize)
        player.release()
    }

    @Test
    fun theLastFilesPictureIsGoneWhileTheNextOneLoads() = runBlocking<Unit> {
        val player = IosMpvPlayer(iosMpvOptions(simulator = true))
        val view = MpvView(player.renderer)
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        player.open(PlaybackSource.Local(getenv("JFR_TEST_CLIP")!!.toKString()), emptyList(), 0)
        withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Playing && it.positionMs > 200 } }
        assertEquals(false, player.renderer.showsBlack)
        player.open(PlaybackSource.Local("/does/not/exist.mkv"), emptyList(), 0)
        withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Error } }
        assertEquals(true, player.renderer.showsBlack)
        player.release()
    }
}

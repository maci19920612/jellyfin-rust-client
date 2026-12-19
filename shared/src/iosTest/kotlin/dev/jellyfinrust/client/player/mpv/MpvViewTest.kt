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
    fun aPlayingPictureIsNotDrawnWhileTheAppIsAwayAndIsDrawnAgainOnReturn() = runBlocking<Unit> {
        val player = IosMpvPlayer(iosMpvOptions(simulator = true))
        val view = MpvView(player.renderer)
        view.contentScaleFactor = 1.0
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        val center = platform.Foundation.NSNotificationCenter.defaultCenter
        var away = 0
        try {
            player.open(PlaybackSource.Local(getenv("JFR_TEST_CLIP")!!.toKString()), emptyList(), 0)
            withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Playing && it.positionMs > 100 } }
            center.postNotificationName(platform.UIKit.UIApplicationDidEnterBackgroundNotification, null)
            // From when the notification returned, nothing touches the GPU, though the file plays on.
            away = player.renderer.framesDrawn
            val leftAt = player.state.value.positionMs
            withTimeout(5_000) { player.state.first { it.positionMs > leftAt + 300 || it.status == PlayerStatus.Ended } }
            assertEquals(away, player.renderer.framesDrawn)
            // Seen again from its start, so that there are frames left to draw after the return.
            player.seekTo(0)
            player.setPaused(false)
            withTimeout(5_000) { player.state.first { it.status == PlayerStatus.Playing && it.positionMs < 500 } }
            assertEquals(away, player.renderer.framesDrawn)
        } finally {
            center.postNotificationName(platform.UIKit.UIApplicationWillEnterForegroundNotification, null)
        }
        withTimeout(5_000) { while (player.renderer.framesDrawn < away + 3) delay(20) } // the picture is back, and moving
        assertEquals(false, player.renderer.showsBlack)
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

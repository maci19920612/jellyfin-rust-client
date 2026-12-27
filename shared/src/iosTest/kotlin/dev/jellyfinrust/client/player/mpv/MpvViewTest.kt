package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSTemporaryDirectory
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.posix.getenv
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class MpvViewTest {
    private val players = mutableListOf<IosMpvPlayer>()

    private fun newPlayer() = IosMpvPlayer(iosMpvOptions(simulator = true)).also { players += it }

    /** Also after a failed assertion: a player left behind keeps its threads and the GPU's context for the tests that follow. */
    @AfterTest
    fun release() {
        // A test that failed in the background: a release there waits for the return, which also tells each player's renderer.
        NSNotificationCenter.defaultCenter.postNotificationName(UIApplicationWillEnterForegroundNotification, null)
        players.forEach { it.release() } // a second release of one the test released itself does nothing
    }

    @Test
    fun drawsAtTheViewsSizeAndFollowsIt() = runBlocking<Unit> {
        val player = newPlayer()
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
    fun raisingTheSubtitlesDrawsAPausedPictureAgain() = runBlocking<Unit> {
        val srt = Path(NSTemporaryDirectory(), "lift.srt")
        SystemFileSystem.sink(srt).buffered().use { it.writeString("1\n00:00:00,000 --> 00:00:02,000\nHello\n") }
        val player = newPlayer()
        val view = MpvView(player.renderer)
        view.contentScaleFactor = 1.0
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        player.setPaused(true)
        player.open(PlaybackSource.Local(getenv("JFR_TEST_CLIP")!!.toKString()), listOf(ExternalSubtitle(srt.toString(), "Test", "eng")), 0)
        val track = withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Paused && it.videoWidth > 0 && it.subtitleTracks.isNotEmpty() } }.subtitleTracks.single()
        player.selectSubtitle(track.id)
        withTimeout(10_000) { player.state.first { s -> s.subtitleTracks.any { it.selected } } }
        delay(500)
        assertEquals("100", player.subtitlePosition)
        val before = player.renderer.framesDrawn
        player.setSubtitleLift(0.25f)
        withTimeout(5_000) { while (player.subtitlePosition != "75" || player.renderer.framesDrawn == before) delay(20) }
        player.setSubtitleLift(0f)
        withTimeout(5_000) { while (player.subtitlePosition != "100") delay(20) }
    }

    @Test
    fun drawsNothingInTheBackgroundAndEverythingAgainAfterIt() = runBlocking<Unit> {
        val player = newPlayer()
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
    }

    @Test
    fun aPlayingPictureIsNotDrawnWhileTheAppIsAwayAndIsDrawnAgainOnReturn() = runBlocking<Unit> {
        val player = newPlayer()
        val view = MpvView(player.renderer)
        view.contentScaleFactor = 1.0
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        val center = NSNotificationCenter.defaultCenter
        var away = 0
        try {
            player.open(PlaybackSource.Local(getenv("JFR_TEST_CLIP")!!.toKString()), emptyList(), 0)
            withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Playing && it.positionMs > 100 } }
            center.postNotificationName(UIApplicationDidEnterBackgroundNotification, null)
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
            center.postNotificationName(UIApplicationWillEnterForegroundNotification, null)
        }
        withTimeout(5_000) { while (player.renderer.framesDrawn < away + 3) delay(20) } // the picture is back, and moving
        assertEquals(false, player.renderer.showsBlack)
    }

    @Test
    fun theLastFilesPictureIsGoneWhileTheNextOneLoads() = runBlocking<Unit> {
        val player = newPlayer()
        val view = MpvView(player.renderer)
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        player.open(PlaybackSource.Local(getenv("JFR_TEST_CLIP")!!.toKString()), emptyList(), 0)
        withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Playing && it.positionMs > 200 } }
        assertEquals(false, player.renderer.showsBlack)
        player.open(PlaybackSource.Local("/does/not/exist.mkv"), emptyList(), 0)
        withTimeout(10_000) { player.state.first { it.status == PlayerStatus.Error } }
        assertEquals(true, player.renderer.showsBlack)
    }
}

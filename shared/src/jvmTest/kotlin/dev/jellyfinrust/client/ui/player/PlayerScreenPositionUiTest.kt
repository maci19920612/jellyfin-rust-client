package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.MediaSegment
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.Dispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The screen, with a real model: the player's position reaches the bar and the times, and only them. */
@OptIn(ExperimentalTestApi::class)
class PlayerScreenPositionUiTest {
    private val quiet = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) = Unit
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) = Unit
    }

    @AfterTest
    fun clearProbe() {
        composedProbe = null
    }

    @Test
    fun theScreenShowsEachTickInTheBarAndTheTimesWithoutRecomposingTheControls() = runComposeUiTest {
        val fake = FakeVideoPlayer()
        val resolved = ResolvedPlayback(movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/v"), emptyList(), 0, "ms1")
        val model = PlayerModel("m1", PlaybackResolver { resolved }, { fake }, quiet, context = Dispatchers.Unconfined, io = Dispatchers.Unconfined)
        var composed = 0
        composedProbe = { composed++ }
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> }, onClose = {}) } }
        fun playing(positionMs: Long, volume: Int = 80) =
            PlayerState(status = PlayerStatus.Playing, positionMs = positionMs, durationMs = 600_000, volume = volume)
        fake.state.value = playing(0)
        waitUntil(timeoutMillis = 5_000) { composed > 0 && fake.state.value.durationMs > 0 }
        waitForIdle()
        onNodeWithTag("player.time").assertTextEquals("0:00")
        val before = composed
        assertTrue(before > 0, "the probe fires")

        repeat(5) {
            fake.state.value = playing(positionMs = (it + 1) * 1_000L)
            waitForIdle()
        }
        onNodeWithTag("player.time").assertTextEquals("0:05")
        onNodeWithTag("player.remaining").assertTextEquals("-9:55")
        onNodeWithTag("player.seek").assertSeekAt(5_000f, 600_000f)
        assertEquals(before, composed, "ticks reach neither the controls nor the screen around them")

        fake.state.value = playing(positionMs = 5_000, volume = 30)
        waitForIdle()
        assertTrue(composed > before, "a change that is not the position does recompose them")
        model.dispose()
    }

    @Test
    fun inASegmentOnlyItsStartAndEndReachTheScreen() = runComposeUiTest {
        val fake = FakeVideoPlayer()
        val resolved = ResolvedPlayback(movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/v"), emptyList(), 0, "ms1")
        val model = PlayerModel(
            "m1", PlaybackResolver { resolved }, { fake }, quiet, context = Dispatchers.Unconfined, io = Dispatchers.Unconfined,
            segments = { listOf(MediaSegment(SegmentKind.Intro, 10_000, 40_000)) },
        )
        var composed = 0
        composedProbe = { composed++ }
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> }, onClose = {}) } }
        fun at(positionMs: Long) {
            fake.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = positionMs, durationMs = 600_000)
            waitForIdle()
        }
        at(9_000)
        onNodeWithTag("player.skip.label", useUnmergedTree = true).assertDoesNotExist()
        at(10_000)
        onNodeWithTag("player.skip").assertTextEquals("Skip intro")
        val before = composed
        repeat(5) { at(11_000L + it * 250) }
        assertEquals(before, composed, "ticks inside the segment change nothing but the times")
        at(40_000)
        onNodeWithTag("player.skip.label", useUnmergedTree = true).assertDoesNotExist()
        model.dispose()
    }

    @Test
    fun thePlayerRaisesItsSubtitlesWhileTheControlsShow() = runComposeUiTest {
        val fake = FakeVideoPlayer()
        val resolved = ResolvedPlayback(movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/v"), emptyList(), 0, "ms1")
        val model = PlayerModel("m1", PlaybackResolver { resolved }, { fake }, quiet, context = Dispatchers.Unconfined, io = Dispatchers.Unconfined)
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> }, onClose = {}) } }
        fake.state.value = PlayerState(status = PlayerStatus.Playing, durationMs = 600_000)
        waitUntil(timeoutMillis = 5_000) { fake.raisedBy > 0f }
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "Playback failed") // the controls go
        waitUntil(timeoutMillis = 5_000) { fake.raisedBy == 0f }
        model.dispose()
    }

    @Test
    fun aReleasedDragStaysWhereItWasLetGoInEveryFrameUntilThePlayerGetsThere() = runComposeUiTest {
        val fake = FakeVideoPlayer()
        val resolved = ResolvedPlayback(movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/v"), emptyList(), 0, "ms1")
        val model = PlayerModel("m1", PlaybackResolver { resolved }, { fake }, quiet, context = Dispatchers.Unconfined, io = Dispatchers.Unconfined)
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> }, onClose = {}) } }
        fun at(positionMs: Long) = PlayerState(status = PlayerStatus.Playing, positionMs = positionMs, durationMs = 600_000)
        fun bar() = onNodeWithTag("player.seek").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        fake.state.value = at(10_000)
        waitForIdle()
        onNodeWithTag("player.seek").performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.3f, centerY))
            moveTo(center)
        }
        waitForIdle()
        val dropped = bar()
        mainClock.autoAdvance = false
        assertTrue(dropped > 200_000f, "the drag moved the bar: $dropped")
        onNodeWithTag("player.seek").performTouchInput { up() }
        repeat(10) {
            if (it == 5) fake.state.value = at(10_250)
            mainClock.advanceTimeByFrame()
            assertEquals(dropped, bar(), 1f, "frame $it")
        }
        assertEquals(1, fake.calls.count { it.startsWith("seekTo=") })
        fake.state.value = at(dropped.toLong() + 500)
        repeat(3) { mainClock.advanceTimeByFrame() }
        assertEquals(dropped + 500, bar(), 1f)
        model.dispose()
    }
}

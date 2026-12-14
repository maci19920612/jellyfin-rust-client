package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import dev.jellyfinrust.client.playback.tileAt
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.down
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import dev.jellyfinrust.client.api.TrickplayInfoDto
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Trickplay
import dev.jellyfinrust.client.playback.TrickplayTile
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.test.Test
import kotlin.test.assertEquals

/** The seek bar's preview: a frame and its time above the thumb while dragging or hovering, as the web player shows. */
@OptIn(ExperimentalTestApi::class)
class PlayerTrickplayUiTest {
    // A 10-minute video with one frame per 10 s: 60 frames in 4 x 4 tiles per sheet.
    private val trickplay = Trickplay("http://h", "m1", "m1", listOf(TrickplayInfoDto(320, 180, 4, 4, 60, 10_000, 1)))
    private val ui = PlayerUi(
        title = "Test Movie",
        player = PlayerState(status = PlayerStatus.Playing, positionMs = 0, durationMs = 600_000, volume = 80),
        trickplay = trickplay,
    )
    private val seeks = mutableListOf<Long>()

    // A loader that fetches nothing, so the previews never reach the network; reset so another test can set the app's own.
    @kotlin.test.BeforeTest
    fun noopLoader() = coil3.SingletonImageLoader.setUnsafe(
        coil3.ImageLoader.Builder(coil3.PlatformContext.INSTANCE).components {
            add(object : coil3.intercept.Interceptor {
                override suspend fun intercept(chain: coil3.intercept.Interceptor.Chain): coil3.request.ImageResult =
                    coil3.request.ErrorResult(null, chain.request, RuntimeException("no network in tests"))
            })
        }.build(),
    )

    @kotlin.test.AfterTest
    fun resetLoader() = coil3.SingletonImageLoader.reset()

    private fun androidx.compose.ui.test.ComposeUiTest.show(state: PlayerUi = ui) = setContent {
        JellyfinTheme {
            Box(Modifier.width(800.dp)) {
                PlayerControls(state, onAction = {}, onSeekTo = { seeks += it }, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {})
            }
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.shownMs(): Long {
        val label = onNode(hasTestTag("player.preview.time"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        val (m, sec) = label.split(":").map { it.toLong() }
        return (m * 60 + sec) * 1000
    }

    private fun androidx.compose.ui.test.ComposeUiTest.thumbMs() =
        onNodeWithTag("player.seek").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong() / 1000 * 1000

    private fun androidx.compose.ui.test.ComposeUiTest.tile() =
        onNodeWithTag("player.preview").fetchSemanticsNode().config[PreviewTileKey]

    @Test
    fun noPreviewUntilTheBarIsDragged() = runComposeUiTest {
        show()
        onNodeWithTag("player.preview").assertDoesNotExist()
    }

    @Test
    fun draggingShowsTheFrameAndTimeAtTheThumbAndFollowsIt() = runComposeUiTest {
        show()
        onNodeWithTag("player.seek").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.25f, centerY))
            moveTo(androidx.compose.ui.geometry.Offset(width * 0.3f, centerY))
        }
        onNodeWithTag("player.preview").assertIsDisplayed()
        val first = tile()
        val firstTime = onNode(hasTestTag("player.preview.time"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        onNodeWithTag("player.seek").performTouchInput { moveTo(androidx.compose.ui.geometry.Offset(width * 0.75f, centerY)) }
        val second = tile()
        val secondTime = onNode(hasTestTag("player.preview.time"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        assert(second.sheet * 16 + second.row * 4 + second.column > first.sheet * 16 + first.row * 4 + first.column) { "$first -> $second" }
        assert(firstTime != secondTime) { "$firstTime -> $secondTime" }
        onNodeWithTag("player.seek").performTouchInput { up() }
        onNodeWithTag("player.preview").assertDoesNotExist()
        assertEquals(1, seeks.size)
    }

    @Test
    fun theTimeAndTileAreThoseOfThePositionUnderTheThumb() = runComposeUiTest {
        show()
        // Dragged to about the middle of the bar.
        onNodeWithTag("player.seek").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.25f, centerY))
            moveTo(center)
        }
        assertEquals(thumbMs(), shownMs()) // the time is the thumb's
        assert(shownMs() in 240_000..330_000) { "around the middle, was ${shownMs()}" }
        assertEquals(trickplay.sheets[0].tileAt(shownMs()), tile())
        onNodeWithTag("player.seek").performTouchInput { up() }
    }

    @Test
    fun hoveringWithAMouseShowsThePreviewAndLeavingHidesIt() = runComposeUiTest {
        show()
        onNodeWithTag("player.seek").performMouseInput { moveTo(center) }
        onNodeWithTag("player.preview").assertIsDisplayed()
        onNode(hasTestTag("player.preview.time"), useUnmergedTree = true).assertTextEquals("5:00")
        onNodeWithTag("player.seek").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(width * 0.95f, centerY)) }
        val ms = shownMs()
        assert(ms in 540_000..600_000) { "near the end, was $ms" }
        assertEquals(trickplay.sheets[0].tileAt(ms), tile())
        onNodeWithTag("player.seek").performMouseInput { exit() }
        onNodeWithTag("player.preview").assertDoesNotExist()
        assertEquals(emptyList(), seeks) // hovering seeks nothing
    }

    @Test
    fun aMouseDragReleasedOffTheBarLeavesNoPreview() = runComposeUiTest {
        show()
        onNodeWithTag("player.seek").performMouseInput {
            moveTo(androidx.compose.ui.geometry.Offset(width * 0.25f, centerY))
            press()
            moveTo(center)
            moveTo(androidx.compose.ui.geometry.Offset(width * 0.6f, -150f))
            release()
            moveTo(androidx.compose.ui.geometry.Offset(width * 0.6f, -200f))
        }
        onNodeWithTag("player.preview").assertDoesNotExist()
    }

    @Test
    fun aHoverFromBeforeTheSheetsWentAwayDoesNotComeBackWithThem() = runComposeUiTest {
        var current by mutableStateOf(ui)
        setContent {
            JellyfinTheme { Box(Modifier.width(800.dp)) { PlayerControls(current, onAction = {}, onSeekTo = {}, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {}) } }
        }
        onNodeWithTag("player.seek").performMouseInput { moveTo(center) }
        onNodeWithTag("player.preview").assertIsDisplayed()
        current = ui.copy(trickplay = null) // an episode switch
        waitForIdle()
        onNodeWithTag("player.preview").assertDoesNotExist()
        onNodeWithTag("player.seek").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(width * 0.5f, -200f)) }
        current = ui
        waitForIdle()
        onNodeWithTag("player.preview").assertDoesNotExist()
    }

    @Test
    fun hoverStillPreviewsAfterTheSheetsChangeStraightToOthers() = runComposeUiTest {
        var current by mutableStateOf(ui)
        setContent { JellyfinTheme { Box(Modifier.width(800.dp)) { PlayerControls(current, onAction = {}, onSeekTo = {}, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {}) } } }
        onNodeWithTag("player.seek").performMouseInput { moveTo(center) }
        onNodeWithTag("player.preview").assertIsDisplayed()
        current = ui.copy(trickplay = trickplay.copy(itemId = "m2", mediaSourceId = "m2")) // the next episode, resolved at once
        waitForIdle()
        onNodeWithTag("player.seek").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(width * 0.3f, centerY)) }
        onNodeWithTag("player.preview").assertIsDisplayed()
    }

    @Test
    fun theBarReportsAHoverOrDragSoTheControlsStayWhileItLasts() = runComposeUiTest {
        val active = mutableListOf<Boolean>()
        setContent {
            JellyfinTheme {
                Box(Modifier.width(800.dp)) {
                    PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}, onSeekBarActive = { active += it })
                }
            }
        }
        onNodeWithTag("player.seek").performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(5_000)
        onNodeWithTag("player.preview").assertIsDisplayed()
        assertEquals(listOf(true), active.distinct().filter { it })
        onNodeWithTag("player.seek").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(width * 0.5f, -200f)) }
        waitForIdle()
        assertEquals(false, active.last())
        // A touch drag held still counts too, and letting go ends it.
        active.clear()
        onNodeWithTag("player.seek").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.25f, centerY))
            moveTo(androidx.compose.ui.geometry.Offset(width * 0.3f, centerY))
        }
        mainClock.advanceTimeBy(5_000)
        assertEquals(true, active.last())
        onNodeWithTag("player.seek").performTouchInput { up() }
        waitForIdle()
        assertEquals(false, active.last())
    }

    @Test
    fun theBarReleasesItsHoldWhenItLeavesWhileHovered() = runComposeUiTest {
        val active = mutableListOf<Boolean>()
        var current by mutableStateOf(ui)
        setContent { JellyfinTheme { Box(Modifier.width(800.dp)) { PlayerContent(current, surface = {}, onAction = {}, onSeek = {}, onSeekBarActive = { active += it }) } } }
        onNodeWithTag("player.seek").performMouseInput { moveTo(center) }
        waitForIdle()
        assertEquals(true, active.last())
        current = ui.copy(error = "x") // the bar goes with the controls
        waitForIdle()
        assertEquals(false, active.last())
    }

    @Test
    fun aBarThatLeavesWithoutAHoverReportsNothing() = runComposeUiTest {
        val active = mutableListOf<Boolean>()
        var current by mutableStateOf(ui)
        setContent { JellyfinTheme { Box(Modifier.width(800.dp)) { PlayerContent(current, surface = {}, onAction = {}, onSeek = {}, onSeekBarActive = { active += it }) } } }
        waitForIdle()
        current = ui.copy(controlsVisible = false) // the auto-hide: not activity
        waitForIdle()
        assertEquals(emptyList(), active)
    }

    @Test
    fun withoutTrickplayDraggingShowsNoPreview() = runComposeUiTest {
        show(ui.copy(trickplay = null))
        onNodeWithTag("player.seek").performTouchInput {
            down(center)
            moveTo(androidx.compose.ui.geometry.Offset(width * 0.6f, centerY))
        }
        onNodeWithTag("player.preview").assertDoesNotExist()
        onNodeWithTag("player.seek").performTouchInput { up() }
        assertEquals(1, seeks.size)
    }
}

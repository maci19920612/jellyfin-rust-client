package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.platform.ScreenBrightness
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SkipButtonUiTest {
    private val actions = mutableListOf<PlayerAction>()
    private val lifts = mutableListOf<Float>()
    private var activity = 0
    private var window by mutableStateOf(DpSize(900.dp, 500.dp))
    private var fontScale by mutableStateOf(1f)
    private val intro = SkipPrompt(SegmentKind.Intro)
    private var ui by mutableStateOf(
        PlayerUi(
            title = "Test Movie", controlsVisible = false, skip = intro,
            player = PlayerState(status = PlayerStatus.Playing, positionMs = 60_000, durationMs = 600_000, videoWidth = 900, videoHeight = 500),
        ),
    )
    private val levels = SwipeLevels(
        object : ScreenBrightness {
            override fun get() = 0.5f
            override fun set(level: Float) = level
            override fun reset() = Unit
        },
        deviceVolume = null,
    )

    private fun ComposeUiTest.show() = setContent {
        JellyfinTheme {
            CompositionLocalProvider(LocalGestureInsets provides WindowInsets(0), LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Box(Modifier.requiredSize(window)) {
                    PlayerContent(
                        ui, surface = {}, onAction = { actions += it }, onSeek = {},
                        onActivity = {
                            activity++
                            ui = ui.copy(controlsVisible = true)
                        },
                        swipeLevels = levels, onSubtitleLift = { lifts += it }, onLock = { ui = ui.copy(locked = it) },
                    )
                }
            }
        }
    }

    private fun ComposeUiTest.bounds(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot()

    @Test
    fun aTapOrAClickSkipsAndLeavesTheControlsHidden() = runComposeUiTest {
        show()
        onNodeWithTag("player.skip").performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf<PlayerAction>(PlayerAction.SkipSegment), actions) // and no pause of the picture behind
        onNodeWithTag("player.skip").performMouseInput { click() }
        waitForIdle()
        assertEquals(2, actions.size)
        assertFalse(ui.controlsVisible)
        // Elsewhere a tap still shows them.
        onNodeWithTag("screen.player").performTouchInput { click(Offset(width * 0.3f, height * 0.5f)) }
        waitForIdle()
        assertTrue(ui.controlsVisible)
    }

    @Test
    fun aSwipeThatStartsOnTheButtonDoesNotSkip() = runComposeUiTest {
        show()
        onNodeWithTag("player.skip").performTouchInput { swipe(center, center - Offset(0f, 200f), durationMillis = 200) }
        // One that stays on the button all the time.
        onNodeWithTag("player.skip").performTouchInput { swipe(Offset(10f, centerY), Offset(width - 10f, centerY), durationMillis = 200) }
        waitForIdle()
        assertEquals(emptyList(), actions)
        assertEquals(0, activity)
        onNodeWithTag("player.skip").performTouchInput { click() }
        waitForIdle()
        assertEquals(1, actions.size)
    }

    @Test
    fun itIsAtTheBottomRightAboveTheControls() = runComposeUiTest {
        show()
        val hidden = bounds("player.skip")
        val screen = bounds("screen.player")
        assertTrue(hidden.right < screen.right && screen.right - hidden.right < 40.dp && screen.bottom - hidden.bottom < 40.dp, "$hidden in $screen")
        ui = ui.copy(controlsVisible = true)
        waitForIdle()
        val shown = bounds("player.skip")
        assertTrue(shown.bottom <= bounds("player.seek").top, "$shown")
        assertEquals(hidden.right, shown.right)
    }

    @Test
    fun theSubtitlesKeepClearOfItAlsoOnASmallPhoneWithLargeFonts() = runComposeUiTest {
        show()
        for ((size, scale) in listOf(DpSize(900.dp, 500.dp) to 1f, DpSize(568.dp, 320.dp) to 2f, DpSize(320.dp, 568.dp) to 2f)) {
            window = size
            fontScale = scale
            for (controls in listOf(false, true)) {
                ui = ui.copy(controlsVisible = controls, skip = intro, player = ui.player.copy(videoWidth = size.width.value.toInt(), videoHeight = size.height.value.toInt()))
                waitForIdle()
                val screen = bounds("screen.player")
                val button = bounds("player.skip")
                assertTrue(button.left >= screen.left && button.right <= screen.right && button.top >= screen.top, "$button in $screen")
                val covered = (screen.bottom - button.top) / (screen.bottom - screen.top)
                assertTrue(lifts.last() >= covered, "$size x$scale controls=$controls: lifted by ${lifts.last()}, covered $covered")
                onNodeWithTag("player.skip").assertTextEquals("Skip intro")
            }
            ui = ui.copy(controlsVisible = false, skip = null)
            waitForIdle()
            assertEquals(0f, lifts.last())
        }
    }

    @Test
    fun itIsReadOutAsAButtonInAPlaceThatAnnouncesIt() = runComposeUiTest {
        ui = ui.copy(skip = null)
        show()
        val place = onNodeWithTag("player.skip")
        val live = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        place.assert(live) // it is there before the button, or nothing would be announced
        place.assertHasNoClickAction()
        ui = ui.copy(skip = intro)
        waitForIdle()
        place.assert(live).assertHasClickAction().assertTextEquals("Skip intro") // one node, with the label as its own
        place.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        ui = ui.copy(skip = SkipPrompt(SegmentKind.Credits, toNextEpisode = true))
        waitForIdle()
        place.assertTextEquals("Next episode")
    }

    @Test
    fun theKeyboardReachesIt() = runComposeUiTest {
        show()
        waitForIdle()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.S) }
        assertEquals(listOf<PlayerAction>(PlayerAction.SkipSegment), actions)
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("player.skip").assertIsFocused()
        onNodeWithTag("player.skip").performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf<PlayerAction>(PlayerAction.SkipSegment, PlayerAction.SkipSegment), actions)
        // It goes, and the player's keys work on.
        ui = ui.copy(skip = null)
        waitForIdle()
        onNodeWithTag("screen.player").assertIsFocused()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Spacebar) }
        assertEquals(PlayerAction.TogglePause, actions.last())
    }

    @Test
    fun itKeepsTheFocusWhenTheControlsHide() = runComposeUiTest {
        ui = ui.copy(controlsVisible = true)
        show()
        waitForIdle()
        onNodeWithTag("player.skip").requestFocus()
        ui = ui.copy(controlsVisible = false)
        waitForIdle()
        onNodeWithTag("player.skip").assertIsFocused()
    }

    @Test
    fun aLockedPlayerAndAnErrorHaveNoButton() = runComposeUiTest {
        ui = ui.copy(locked = true)
        show()
        onNodeWithTag("player.skip.label", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("player.skip").assertHasNoClickAction()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.S) } // only shows the unlock button
        assertEquals(emptyList(), actions)
        onNodeWithTag("player.unlock").performTouchInput { click() }
        waitForIdle()
        onNodeWithTag("player.skip").performClick()
        assertEquals(1, actions.size)
        ui = ui.copy(error = "Playback failed")
        waitForIdle()
        onNodeWithTag("player.skip").assertDoesNotExist()
        assertEquals(0f, lifts.last())
    }

    @Test
    fun anAutomaticSkipIsToldAndCanBeUndone() = runComposeUiTest {
        ui = ui.copy(skip = null)
        show()
        ui = ui.copy(skip = intro.copy(done = true))
        waitForIdle()
        onNodeWithTag("player.skip").assertTextEquals("Intro skipped").assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        onNodeWithTag("player.skip.undo").assertTextEquals("Undo").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        onNodeWithTag("player.skip.undo").performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf<PlayerAction>(PlayerAction.UndoSkip), actions)
        assertFalse(ui.controlsVisible)
        onNodeWithTag("player.skip.undo").requestFocus()
        onNodeWithTag("player.skip.undo").performKeyInput { pressKey(Key.Enter) }
        assertEquals(2, actions.size)
        // The button takes its place, and the player's keys still work.
        ui = ui.copy(skip = intro)
        waitForIdle()
        onNodeWithTag("player.skip.undo").assertDoesNotExist()
        onNodeWithTag("player.skip").assertTextEquals("Skip intro")
        onNodeWithTag("screen.player").assertIsFocused()
        ui = ui.copy(skip = intro.copy(done = true), locked = true)
        waitForIdle()
        onNodeWithTag("player.skip.undo").assertDoesNotExist()
    }

    @Test
    fun theUndoButtonHasRoomOnASmallPhoneWithLargeFonts() = runComposeUiTest {
        window = DpSize(320.dp, 568.dp)
        fontScale = 2f
        ui = ui.copy(skip = SkipPrompt(SegmentKind.Commercial, done = true))
        show()
        val undo = bounds("player.skip.undo")
        val label = bounds("player.skip")
        val screen = bounds("screen.player")
        assertTrue(undo.right <= screen.right && undo.right - undo.left >= 48.dp && label.right <= undo.left && label.left >= screen.left, "$label $undo in $screen")
    }
}

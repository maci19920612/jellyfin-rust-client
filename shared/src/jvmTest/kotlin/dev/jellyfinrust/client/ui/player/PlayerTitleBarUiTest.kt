package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.platform.DeviceLevel
import dev.jellyfinrust.client.platform.ScreenBrightness
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PlayerTitleBarUiTest {
    private val episode = PlayerUi(
        title = "A Series With A Rather Long Name For Testing",
        episodeTitle = "S1:E2 - An Episode With A Rather Long Name Too",
        player = PlayerState(status = PlayerStatus.Playing, durationMs = 60_000),
    )

    private val long = episode.copy(
        title = "A Series With A Name So Long That No Phone Has The Room To Show It On A Single Line, Not Even In Landscape With Small Fonts",
        episodeTitle = "S1:E2 - An Episode With A Name So Long That No Phone Has The Room To Show It On A Single Line, Not Even In Landscape With Small Fonts",
    )

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    /** The text is on screen to its last letter. */
    private fun SemanticsNodeInteraction.assertAllReadable() {
        assertIsDisplayed()
        val layout = layout()
        // Not hasVisualOverflow: it compares the width the text could have had, not the width of its lines.
        assertFalse(layout.didOverflowHeight, "cut off below")
        for (line in 0 until layout.lineCount) assertTrue(layout.getLineRight(line) <= layout.size.width + 1, "cut off at the side")
        assertFalse(layout.isLineEllipsized(layout.lineCount - 1), "ends in dots")
    }

    /** One line that ends in dots, with at least its first [shown] letters on screen. */
    private fun SemanticsNodeInteraction.assertCutOff(shown: Int = 1) {
        assertIsDisplayed()
        val layout = layout()
        assertEquals(1, layout.lineCount)
        assertTrue(layout.isLineEllipsized(0), "ends in dots")
        assertTrue(layout.getLineEnd(0, visibleEnd = true) >= shown, "the first $shown letters are shown")
    }

    private fun ComposeUiTest.show(ui: PlayerUi, width: Int, height: Int, fontScale: Float = 1f) = setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
            JellyfinTheme { Box(Modifier.size(width.dp, height.dp)) { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}) } }
        }
    }

    @Test
    fun namesThatFitAreShownInFullOnOneLineEach() {
        val short = episode.copy(title = "Test Show", episodeTitle = "S1:E2 - Pilot")
        for (fontScale in listOf(1f, 1.3f, 2f)) runComposeUiTest {
            show(short, 360, 740, fontScale)
            for (tag in listOf("player.title", "player.episodeTitle")) {
                onNodeWithTag(tag).assertAllReadable()
                assertEquals(1, onNodeWithTag(tag).layout().lineCount)
            }
            val series = onNodeWithTag("player.title").getUnclippedBoundsInRoot()
            val name = onNodeWithTag("player.episodeTitle").getUnclippedBoundsInRoot()
            assertTrue(name.top >= series.bottom, "the episode is under the series")
        }
    }

    @Test
    fun longNamesEndInDotsAfterOneLineAndKeepTheNumbers() {
        for (fontScale in listOf(1f, 1.3f, 2f)) runComposeUiTest {
            show(long, 360, 740, fontScale)
            // Screen readers still get the whole names.
            onNodeWithTag("player.title").assertTextEquals(long.title).assertCutOff()
            onNodeWithTag("player.episodeTitle").assertTextEquals(long.episodeTitle!!).assertCutOff(shown = "S1:E2".length)
        }
    }

    @Test
    fun aFilmsLongNameEndsInDotsAfterOneLine() = runComposeUiTest {
        show(PlayerUi(title = long.title), 360, 740)
        onNodeWithTag("player.title").assertTextEquals(long.title).assertCutOff()
        onNodeWithTag("player.episodeTitle").assertDoesNotExist()
    }

    @Test
    fun theLastLineStandsOutFromAWhitePicture() = runComposeUiTest {
        setContent { JellyfinTheme { PlayerContent(episode, surface = { Box(it.background(Color.White)) }, onAction = {}, onSeek = {}) } }
        val pixels = onNodeWithTag("player.episodeTitle").captureToImage().toPixelMap()
        // White on this grey has a contrast of at least 4.5:1. The corner is behind no letter.
        assertTrue(pixels[0, pixels.height - 1].red < 0.465f, "the scrim is dark behind the line")
    }

    @Test
    fun aShortTitleIsLevelWithTheBackButton() = runComposeUiTest {
        setContent { JellyfinTheme { PlayerContent(PlayerUi(title = "Test Movie"), surface = {}, onAction = {}, onSeek = {}) } }
        val title = onNodeWithTag("player.title").getUnclippedBoundsInRoot()
        val button = onNodeWithTag("player.close").getUnclippedBoundsInRoot()
        assertEquals(((button.top + button.bottom) / 2).value, ((title.top + title.bottom) / 2).value, 1f)
    }

    @Test
    fun aFilmHasOneLine() = runComposeUiTest {
        setContent { JellyfinTheme { PlayerContent(PlayerUi(title = "Test Movie"), surface = {}, onAction = {}, onSeek = {}) } }
        onNodeWithTag("player.title").assertTextEquals("Test Movie")
        onNodeWithTag("player.episodeTitle").assertDoesNotExist()
    }

    @Test
    fun theLinesChangeWithTheEpisode() = runComposeUiTest {
        var ui by mutableStateOf(PlayerUi(title = "Series", episodeTitle = "S1:E1 - One"))
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}) } }
        onNodeWithTag("player.episodeTitle").assertTextEquals("S1:E1 - One")
        ui = ui.copy(episodeTitle = "S1:E2 - Two")
        onNodeWithTag("player.title").assertTextEquals("Series")
        onNodeWithTag("player.episodeTitle").assertTextEquals("S1:E2 - Two")
    }

    @Test
    fun anErrorIsUnderTheLinesAlsoOnALowScreenWithLargeFonts() = runComposeUiTest {
        show(long.copy(error = "Couldn't play this file. The server says that it has no such file any more."), 740, 360, fontScale = 2f)
        onNodeWithTag("player.error").assertAllReadable()
        // How many lines it takes depends on the system's font: it has to wrap, and what follows fits under it either way.
        assertTrue(onNodeWithTag("player.error").layout().lineCount >= 2, "the error wraps")
        val lines = onNodeWithTag("player.episodeTitle").getUnclippedBoundsInRoot()
        val error = onNodeWithTag("player.error").getUnclippedBoundsInRoot()
        val back = onNodeWithText("Back").getUnclippedBoundsInRoot()
        assertTrue(error.top >= lines.bottom, "the error is under the title")
        assertTrue(back.top >= error.bottom && back.bottom <= 360.dp, "the button is under the error, on the screen")
    }

    /** On a low screen with the largest fonts, as raw as the text of an exception can be. */
    private val longError = long.copy(error = "java.io.IOException: " + "unexpected end of stream on the connection to the server; ".repeat(8), controlsVisible = true)

    private fun ComposeUiTest.showLongError(actions: MutableList<PlayerAction>, levels: MutableList<Float>) {
        val level = object : ScreenBrightness, DeviceLevel {
            override fun get() = 0.5f
            override fun set(level: Float) = level.also { levels += it }
            override fun reset() = Unit
        }
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalGestureInsets provides WindowInsets(0)) {
                JellyfinTheme {
                    Box(Modifier.size(740.dp, 360.dp)) {
                        PlayerContent(longError, surface = {}, onAction = { actions += it }, onSeek = {}, swipeLevels = SwipeLevels(level, level))
                    }
                }
            }
        }
    }

    @Test
    fun aLongErrorIsReadFromItsStartAndScrollsToTheButton() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        val levels = mutableListOf<Float>()
        showLongError(actions, levels)
        val lines = onNodeWithTag("player.episodeTitle").getUnclippedBoundsInRoot()
        assertTrue(onNodeWithTag("player.error").getUnclippedBoundsInRoot().top >= lines.bottom, "the error begins under the title")
        // A finger scrolls it, and changes neither the volume nor the brightness.
        repeat(10) { onNodeWithTag("screen.player").performTouchInput { swipe(Offset(width * 0.25f, 340f), Offset(width * 0.25f, 140f), 200) } }
        waitForIdle()
        assertEquals(emptyList(), levels)
        assertEquals(emptyList(), actions)
        val back = onNodeWithText("Back").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(back.top >= lines.bottom && back.bottom <= 360.dp, "the whole button is on the screen")
        onNodeWithTag("player.close").assertIsDisplayed()
        onNodeWithText("Back").performClick()
        assertEquals(listOf<PlayerAction>(PlayerAction.Close), actions)
    }

    @Test
    fun theKeyboardReachesTheButtonUnderALongError() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        showLongError(actions, mutableListOf())
        // The arrow, then the button, whatever is focusable between them.
        val button = hasText("Back") and hasClickAction()
        for (i in 1..4) {
            if (onAllNodes(button and isFocused()).fetchSemanticsNodes().isNotEmpty()) break
            onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
        }
        onNode(button).assertIsFocused().assertIsDisplayed()
        assertTrue(onNode(button).getUnclippedBoundsInRoot().bottom <= 360.dp, "it scrolled into view")
        onNode(button).performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf<PlayerAction>(PlayerAction.Close), actions)
    }

    @Test
    fun aShortErrorIsInTheMiddleOfTheRoomUnderTheTitle() = runComposeUiTest {
        show(episode.copy(error = "Couldn't play this file."), 360, 740)
        val top = onNodeWithTag("player.error").getUnclippedBoundsInRoot().top
        val bottom = onNode(hasText("Back") and hasClickAction()).getUnclippedBoundsInRoot().bottom
        // The bar is 64 dp high and fades for another 24.
        assertEquals((88f + 740f) / 2, (top + bottom).value / 2, 6f)
    }

    private fun ComposeUiTest.showLong(swipeLevels: SwipeLevels? = null, onSwipe: (Boolean) -> Unit = {}): () -> Boolean {
        var ui by mutableStateOf(long)
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalGestureInsets provides WindowInsets(0)) {
                JellyfinTheme {
                    Box(Modifier.size(360.dp, 740.dp)) {
                        PlayerContent(
                            ui, surface = {}, onAction = {}, onSeek = {}, swipeLevels = swipeLevels, onLevelSwipe = onSwipe,
                            onLock = { ui = ui.copy(locked = it) },
                        )
                    }
                }
            }
        }
        return { ui.locked }
    }

    @Test
    fun longNamesLeaveTheLockButtonItsPlaceWithLargeFonts() = runComposeUiTest {
        val locked = showLong()
        val lock = onNodeWithTag("player.lock").getUnclippedBoundsInRoot()
        val close = onNodeWithTag("player.close").getUnclippedBoundsInRoot()
        assertEquals(close.top, lock.top, "level with the arrow")
        for (tag in listOf("player.title", "player.episodeTitle")) {
            val lines = onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue(lines.left >= close.right && lines.right <= lock.left, "$tag is between the buttons")
        }
        onNodeWithTag("player.lock").performClick()
        waitForIdle()
        assertTrue(locked())
        onNodeWithTag("player.title").assertDoesNotExist()
        // A second tap on the same spot shows the unlock button, a third one presses it.
        val unlock = onNodeWithTag("player.unlock").getUnclippedBoundsInRoot()
        assertEquals((lock.left + lock.right) / 2, (unlock.left + unlock.right) / 2)
        assertEquals((lock.top + lock.bottom) / 2, (unlock.top + unlock.bottom) / 2)
        onNodeWithTag("player.unlock").performClick()
        waitForIdle()
        onNodeWithTag("player.unlock").performClick()
        waitForIdle()
        assertFalse(locked())
        onNodeWithTag("player.title").assertIsDisplayed()
    }

    @Test
    fun aSwipeBeginsRightUnderTheTitle() = runComposeUiTest {
        val swiping = mutableListOf<Boolean>()
        val level = object : ScreenBrightness, DeviceLevel {
            override fun get() = 0.5f
            override fun set(level: Float) = level
            override fun reset() = Unit
        }
        showLong(SwipeLevels(level, level)) { swiping += it }
        // In the part of the scrim that fades, 24 dp high under the bar's own 8.
        val y = onNodeWithTag("player.episodeTitle").getUnclippedBoundsInRoot().bottom.value + 8 + 12
        onNodeWithTag("screen.player").performTouchInput { swipe(Offset(width * 0.25f, y), Offset(width * 0.25f, y + 100), 200) }
        waitForIdle()
        assertEquals(listOf(true, false), swiping)
        onNodeWithTag("player.title").assertIsDisplayed()
    }

    @Test
    fun longNamesAreClearOfTheMiddleOfALowScreenWithLargeFonts() = runComposeUiTest {
        show(long, 640, 320, fontScale = 2f)
        onNodeWithTag("player.title").assertCutOff()
        onNodeWithTag("player.episodeTitle").assertCutOff(shown = "S1:E2".length)
        val name = onNodeWithTag("player.episodeTitle").getUnclippedBoundsInRoot()
        assertTrue(name.bottom <= 320.dp / 3, "most of the picture is free")
        assertTrue(name.bottom < onNodeWithTag("player.seek").getUnclippedBoundsInRoot().top, "the seek bar is under the title")
    }
}

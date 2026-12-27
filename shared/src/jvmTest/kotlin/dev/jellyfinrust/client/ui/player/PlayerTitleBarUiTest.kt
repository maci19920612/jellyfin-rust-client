package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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

    @Test
    fun longNamesCanBeReadInFullOnAPhoneInPortrait() {
        for (fontScale in listOf(1f, 1.3f, 2f)) runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    JellyfinTheme { Box(Modifier.size(360.dp, 740.dp)) { PlayerContent(episode, surface = {}, onAction = {}, onSeek = {}) } }
                }
            }
            onNodeWithTag("player.title").assertTextEquals(episode.title).assertAllReadable()
            onNodeWithTag("player.episodeTitle").assertTextEquals(episode.episodeTitle!!).assertAllReadable()
            val series = onNodeWithTag("player.title").getUnclippedBoundsInRoot()
            val name = onNodeWithTag("player.episodeTitle").getUnclippedBoundsInRoot()
            assertTrue(name.top >= series.bottom, "the episode is under the series")
        }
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
        val failed = episode.copy(episodeTitle = "S1:E10 - An Episode With A Name So Long That It Needs Two Lines Even Here", error = "Couldn't play this file.")
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                JellyfinTheme { Box(Modifier.size(740.dp, 360.dp)) { PlayerContent(failed, surface = {}, onAction = {}, onSeek = {}) } }
            }
        }
        onNodeWithTag("player.title").assertTextEquals(failed.title).assertAllReadable()
        onNodeWithTag("player.episodeTitle").assertTextEquals(failed.episodeTitle!!).assertAllReadable()
        onNodeWithTag("player.error").assertAllReadable()
        val lines = onNodeWithTag("player.episodeTitle").getUnclippedBoundsInRoot()
        val error = onNodeWithTag("player.error").getUnclippedBoundsInRoot()
        val back = onNodeWithText("Back").getUnclippedBoundsInRoot()
        assertTrue(error.top >= lines.bottom, "the error is under the title")
        assertTrue(back.top >= error.bottom && back.bottom <= 360.dp, "the button is under the error, on the screen")
    }
}

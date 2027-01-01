package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PlayerSoundOnlyAndPipUiTest {
    private val base = PlayerUi(
        title = "Example Film",
        player = PlayerState(status = PlayerStatus.Playing, positionMs = 15_000, durationMs = 120_000),
        soundOnlySupported = true,
        pipSupported = true,
    )

    @Test
    fun soundOnlyButtonExposesToggleStateAndReplacesVideoSurfaceWithTitleOrPoster() = runComposeUiTest {
        var ui by mutableStateOf(base)
        var surfaceComposed = 0
        setContent {
            JellyfinTheme {
                PlayerContent(
                    ui,
                    surface = { surfaceComposed++ },
                    onAction = { if (it == PlayerAction.ToggleSoundOnly) ui = ui.copy(soundOnly = !ui.soundOnly) },
                    onSeek = {},
                )
            }
        }
        val button = onNodeWithTag("player.soundOnly")
        button.assertIsOff()
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
        onNodeWithTag("player.pip").assertExists()
        assertTrue(surfaceComposed > 0)

        button.performClick()
        waitForIdle()
        assertTrue(ui.soundOnly)
        button.assertIsOn()
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
        onNodeWithTag("player.pip").assertDoesNotExist()
        onNode(hasText("Example Film") and hasAnyAncestor(hasTestTag("player.soundOnlyTitle"))).assertExists()

        // When a poster URL is provided, the poster node is shown instead of the title fallback.
        val before = surfaceComposed
        ui = ui.copy(posterUrl = "http://invalid.test/poster.jpg")
        waitForIdle()
        onNodeWithTag("player.soundOnlyPoster").assertExists()
        assertEquals(before, surfaceComposed)

        // Turning sound-only off brings back the video surface and PiP button.
        button.performClick()
        waitForIdle()
        assertFalse(ui.soundOnly)
        onNodeWithTag("player.soundOnlyPoster").assertDoesNotExist()
        onNodeWithTag("player.pip").assertExists()
    }

    @Test
    fun manualPipButtonDispatchesEnterPipAndHidesWhenUnsupported() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        var ui by mutableStateOf(base)
        setContent {
            JellyfinTheme { PlayerContent(ui, surface = {}, onAction = { actions += it }, onSeek = {}) }
        }
        onNodeWithTag("player.pip").performClick()
        assertEquals(listOf<PlayerAction>(PlayerAction.EnterPip), actions)

        ui = ui.copy(pipSupported = false)
        waitForIdle()
        onNodeWithTag("player.pip").assertDoesNotExist()
    }

    @Test
    fun pipModeHidesControlsAndLockOverlayWhileKeepingVideoSurface() = runComposeUiTest {
        var surfaceShown = false
        val ui = base.copy(inPip = true, locked = true, controlsVisible = true)
        setContent {
            JellyfinTheme {
                PlayerContent(ui, surface = { surfaceShown = true }, onAction = {}, onSeek = {})
            }
        }
        assertTrue(surfaceShown)
        onNodeWithTag("player.playPause").assertDoesNotExist()
        onNodeWithTag("player.close").assertDoesNotExist()
        onNodeWithTag("player.lock").assertDoesNotExist()
        onNodeWithTag("player.unlock").assertDoesNotExist()
        onNodeWithTag("player.soundOnly").assertDoesNotExist()
        onNodeWithTag("player.pip").assertDoesNotExist()
    }

    @Test
    fun soundOnlyAndPipButtonsAreHiddenOnDesktopDefaults() = runComposeUiTest {
        val desktopUi = base.copy(soundOnlySupported = false, pipSupported = false)
        setContent {
            JellyfinTheme { PlayerContent(desktopUi, surface = {}, onAction = {}, onSeek = {}) }
        }
        onNodeWithTag("player.soundOnly").assertDoesNotExist()
        onNodeWithTag("player.pip").assertDoesNotExist()
    }

    @Test
    fun nextEpisodeQuestionInPipHidesButtonsAndShowsCompactLabel() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                NextEpisodeQuestion(EpisodeLink("e2", "S1:E2 - Next"), onPlay = {}, onExit = {}, inPip = true)
            }
        }
        onNodeWithTag("screen.nextQuestion.pip").assertExists()
        onNodeWithText("S1:E2 - Next").assertExists()
        onNodeWithTag("nextQuestion.play").assertDoesNotExist()
        onNodeWithTag("nextQuestion.exit").assertDoesNotExist()
    }

    @Test
    fun soundOnlyToggleButtonHasExpectedToggleableState() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                PlayerContent(base.copy(soundOnly = true), surface = {}, onAction = {}, onSeek = {})
            }
        }
        onNodeWithContentDescription("Sound only").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On),
        )
    }

    @Test
    fun aFileWithoutSoundHasNoSoundOnlyButton() = runComposeUiTest {
        val silent = base.copy(streams = listOf(MediaStream(index = 0, type = "Video")))
        setContent { JellyfinTheme { PlayerContent(silent, surface = {}, onAction = {}, onSeek = {}) } }
        onNodeWithTag("player.soundOnly").assertDoesNotExist()
        onNodeWithTag("player.pip").assertExists()
    }

    @Test
    fun whatTakesThePicturesPlaceStaysBetweenTheBars() = runComposeUiTest {
        var ui by mutableStateOf(base.copy(soundOnly = true, posterUrl = "http://invalid.test/poster.jpg"))
        setContent { JellyfinTheme { Box(Modifier.size(700.dp, 330.dp)) { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}) } } }
        waitForIdle()
        val seek = onNodeWithTag("player.seek").fetchSemanticsNode().boundsInRoot
        val close = onNodeWithTag("player.close").fetchSemanticsNode().boundsInRoot
        ui = ui.copy(posterUrl = null)
        waitForIdle()
        val title = onNodeWithTag("player.soundOnlyTitle").fetchSemanticsNode().boundsInRoot
        assertTrue(title.top >= close.bottom && title.bottom <= seek.top, "$close $title $seek")
    }

    @Test
    fun anErrorInTheWindowIsOnlyItsText() = runComposeUiTest {
        setContent { JellyfinTheme { PlayerContent(base.copy(inPip = true, error = "It failed"), surface = {}, onAction = {}, onSeek = {}) } }
        onNodeWithText("It failed").assertExists()
        onNodeWithTag("player.close").assertDoesNotExist()
    }
}

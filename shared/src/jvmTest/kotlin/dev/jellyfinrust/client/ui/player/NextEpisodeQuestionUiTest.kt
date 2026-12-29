package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class NextEpisodeQuestionUiTest {
    private val next = EpisodeLink("e2", "S1:E2 · Two")
    private val answers = mutableListOf<String>()
    private val quiet = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) = Unit
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) = Unit
    }

    private val player = FakeVideoPlayer()

    /** Plays the first of two episodes, and asks at its end. */
    private fun askingModel(): PlayerModel {
        val series = listOf(episode("e1", number = 1, name = "One"), episode("e2", number = 2, name = "Two"))
        return PlayerModel(
            "e1", { id -> ResolvedPlayback(series.first { it.id == id }, PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") }, { player }, quiet,
            context = Dispatchers.Unconfined, io = Dispatchers.Unconfined, episodes = { _, _ -> series }, afterEpisode = { AfterEpisode.Ask },
        )
    }

    private fun androidx.compose.ui.test.ComposeUiTest.ask(modifier: Modifier = Modifier) = setContent {
        JellyfinTheme { Box(modifier) { NextEpisodeQuestion(next, onPlay = { answers += "play" }, onExit = { answers += "exit" }) } }
    }

    @Test
    fun itNamesTheEpisodeAndTakesBothAnswers() = runComposeUiTest {
        ask()
        onNodeWithText("Play the next episode?").assertIsDisplayed()
        onNodeWithText("S1:E2 · Two").assertIsDisplayed()
        onNodeWithTag("nextQuestion.play").performClick()
        onNodeWithTag("nextQuestion.exit").performClick()
        assertEquals(listOf("play", "exit"), answers)
    }

    @Test
    fun enterPlaysAtOnceAndEscapeLeaves() = runComposeUiTest {
        ask()
        onNodeWithTag("nextQuestion.play").assertIsFocused()
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.Enter) }
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.Escape) }
        assertEquals(listOf("play", "exit"), answers)
    }

    @Test
    fun escapeLeavesFullscreenFirstAsInThePlayer() = runComposeUiTest {
        var fullscreen by mutableStateOf(false)
        setContent {
            JellyfinTheme { NextEpisodeQuestion(next, onPlay = {}, onExit = { answers += "exit" }, fullscreen = fullscreen, onToggleFullscreen = { fullscreen = !fullscreen }) }
        }
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.F) }
        runOnIdle { assertTrue(fullscreen) }
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.Escape) }
        runOnIdle { assertEquals(false to emptyList<String>(), fullscreen to answers.toList()) }
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.Escape) }
        runOnIdle { assertEquals(listOf("exit"), answers) }
    }

    @Test
    fun theKeyboardReachesBothButtons() = runComposeUiTest {
        ask()
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("nextQuestion.exit").assertIsFocused()
        onNodeWithTag("nextQuestion.exit").performKeyInput { pressKey(Key.DirectionLeft) }
        onNodeWithTag("nextQuestion.play").assertIsFocused()
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.DirectionRight) }
        onNodeWithTag("nextQuestion.exit").performKeyInput { pressKey(Key.Spacebar) } // no pause, as in the player
        assertEquals(listOf("exit"), answers)
    }

    @Test
    fun theArrowsAlsoReachAButtonBelowTheOther() = runComposeUiTest {
        ask(Modifier.size(180.dp, 400.dp))
        assertTrue(onNodeWithTag("nextQuestion.exit").getUnclippedBoundsInRoot().top > onNodeWithTag("nextQuestion.play").getUnclippedBoundsInRoot().top)
        onNodeWithTag("nextQuestion.play").performKeyInput { pressKey(Key.DirectionDown) }
        onNodeWithTag("nextQuestion.exit").assertIsFocused()
        onNodeWithTag("nextQuestion.exit").performKeyInput { pressKey(Key.DirectionLeft) }
        onNodeWithTag("nextQuestion.play").assertIsFocused()
    }

    @Test
    fun aScreenReaderHearsTheQuestionWhenItAppearsAndTheEpisodeOnTheButton() = runComposeUiTest {
        ask()
        onNodeWithTag("screen.nextQuestion").assert(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Play the next episode?"))
        onNodeWithText("Play the next episode?").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        onNodeWithTag("nextQuestion.play").assertContentDescriptionEquals("Play next: S1:E2 · Two")
    }

    /** The picture is what keeps the device's screen on: Android's view for as long as it is shown, iOS's while it plays. */
    @Test
    fun thePictureLeavesTheScreenWithTheQuestionAndIsBackWithTheNextEpisode() = runComposeUiTest {
        val model = askingModel()
        var closed = 0
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, modifier -> Box(modifier.testTag("picture")) }, onClose = { closed++ }) } }
        onNodeWithTag("picture").assertExists()
        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        onNodeWithTag("nextQuestion.play").assertIsFocused()
        onNodeWithTag("picture").assertDoesNotExist()
        onNodeWithTag("screen.player").assertDoesNotExist()
        onNodeWithTag("nextQuestion.play").performClick()
        onNodeWithTag("picture").assertExists()
        onNodeWithTag("screen.player").assertIsFocused() // the player's keys work again
        assertEquals("http://h/e2", (player.opened?.first as PlaybackSource.Remote).url)
        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(0, closed) // the last episode: the model leaves by itself, not the screen
        model.dispose()
    }

    @Test
    fun exitClosesThePlayer() = runComposeUiTest {
        val model = askingModel()
        var closed = 0
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> }, onClose = { closed++ }) } }
        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        onNodeWithTag("nextQuestion.exit").performClick()
        assertEquals(1, closed)
        assertEquals(1, player.calls.count { it == "open" })
        model.dispose()
    }

    @Test
    fun bothAnswersCanBeReachedOnALowScreen() = runComposeUiTest {
        ask(Modifier.size(320.dp, 120.dp))
        onNodeWithTag("nextQuestion.play").performScrollTo().assertIsDisplayed()
        onNodeWithTag("nextQuestion.exit").performScrollTo().assertIsDisplayed()
    }
}

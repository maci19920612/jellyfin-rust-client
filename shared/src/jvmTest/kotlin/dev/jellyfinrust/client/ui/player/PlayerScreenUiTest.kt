package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class PlayerScreenUiTest {
    private val playing = PlayerUi(
        title = "Test Movie",
        player = PlayerState(status = PlayerStatus.Playing, positionMs = 751_000, durationMs = 6_720_000),
    )

    @Test
    fun showsTime() = runComposeUiTest {
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onTogglePause = {}, onSeek = {}, onClose = {}) } }
        onNodeWithTag("player.time").assertTextEquals("12:31 / 1:52:00")
        onNodeWithText("Test Movie").assertExists()
    }

    @Test
    fun playPauseCallsBack() = runComposeUiTest {
        var toggles = 0
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onTogglePause = { toggles++ }, onSeek = {}, onClose = {}) } }
        onNodeWithTag("player.playPause").performClick()
        assertEquals(1, toggles)
    }

    @Test
    fun seekSliderSeeks() = runComposeUiTest {
        var seekedTo = -1L
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onTogglePause = {}, onSeek = { seekedTo = it }, onClose = {}) } }
        onNodeWithTag("player.seek").performSemanticsAction(SemanticsActions.SetProgress) { assertEquals(true, it(3_360_000f)) }
        assertEquals(3_360_000L, seekedTo)
    }

    @Test
    fun closeCallsBack() = runComposeUiTest {
        var closed = 0
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onTogglePause = {}, onSeek = {}, onClose = { closed++ }) } }
        onNodeWithTag("player.close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun hiddenControlsLeaveOnlyThePicture() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                PlayerContent(playing.copy(controlsVisible = false), surface = {}, onTogglePause = {}, onSeek = {}, onClose = {})
            }
        }
        onNodeWithTag("player.playPause").assertDoesNotExist()
        onNodeWithTag("player.close").assertDoesNotExist()
    }

    @Test
    fun errorIsShownWithAWayBack() = runComposeUiTest {
        var closed = 0
        val failed = PlayerUi(title = "Test Movie", error = "Playback isn't supported on this device yet.")
        setContent { JellyfinTheme { PlayerContent(failed, surface = {}, onTogglePause = {}, onSeek = {}, onClose = { closed++ }) } }
        onNodeWithText("Playback isn't supported on this device yet.").assertExists()
        onNodeWithTag("player.playPause").assertDoesNotExist()
        onNodeWithTag("player.close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun loadingShowsASpinner() = runComposeUiTest {
        val loading = PlayerUi(title = "Test Movie", player = PlayerState(status = PlayerStatus.Loading))
        setContent { JellyfinTheme { PlayerContent(loading, surface = {}, onTogglePause = {}, onSeek = {}, onClose = {}) } }
        onNodeWithTag("player.loading").assertExists()
    }
}

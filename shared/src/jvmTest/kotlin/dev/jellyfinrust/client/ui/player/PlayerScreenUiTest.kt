package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.requestFocus
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PlayerScreenUiTest {
    private val playing = PlayerUi(
        title = "Test Movie",
        player = PlayerState(status = PlayerStatus.Playing, positionMs = 751_000, durationMs = 6_720_000),
    )

    @Test
    fun showsTime() = runComposeUiTest {
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = {}, onSeek = {}) } }
        // As on the web: elapsed on the left of the seek bar, what is left on its right.
        onNodeWithTag("player.time").assertTextEquals("12:31")
        onNodeWithTag("player.remaining").assertTextEquals("-1:39:29")
        onNodeWithText("Test Movie").assertExists()
    }

    @Test
    fun tapOnVideoWithControlsShownTogglesPlayback() = runComposeUiTest {
        var toggles = 0
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = { if (it == PlayerAction.TogglePause) toggles++ }, onSeek = {}) } }
        onNodeWithTag("screen.player").performTouchInput { click(center) }
        assertEquals(1, toggles)
    }

    @Test
    fun tapOnVideoWithControlsHiddenOnlyShowsThem() = runComposeUiTest {
        var toggles = 0
        var ui by mutableStateOf(playing.copy(controlsVisible = false))
        setContent {
            JellyfinTheme {
                PlayerContent(
                    ui, surface = {},
                    onAction = { if (it == PlayerAction.TogglePause) toggles++ }, onSeek = {},
                    // As PlayerModel.onUserActivity: the press itself shows the controls.
                    onActivity = { ui = ui.copy(controlsVisible = true) },
                )
            }
        }
        onNodeWithTag("screen.player").performTouchInput { click(center) }
        assertEquals(0, toggles)
        onNodeWithTag("player.playPause").assertExists()
    }

    @Test
    fun tapsOnEmptyPartsOfTheBarsDoNotToggle() = runComposeUiTest {
        var toggles = 0
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = { if (it == PlayerAction.TogglePause) toggles++ }, onSeek = {}) } }
        onNodeWithText("Test Movie").performTouchInput { click(center) }
        onNodeWithTag("player.endsAt").performTouchInput { click(center) }
        onNodeWithTag("player.time").performTouchInput { click(center) }
        // The empty space of the button row, between "Ends at" and the right-hand buttons.
        val row = onNodeWithTag("player.playPause").getUnclippedBoundsInRoot()
        val rowY = (row.top + row.bottom) / 2
        onNodeWithTag("screen.player").performTouchInput { click(Offset(width * 0.55f, rowY.toPx())) }
        // Right of the title text, in the title bar.
        onNodeWithTag("screen.player").performTouchInput { click(Offset(width * 0.8f, 20.dp.toPx())) }
        assertEquals(0, toggles)
    }

    @Test
    fun swipeAcrossTheVideoDoesNotToggle() = runComposeUiTest {
        var toggles = 0
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = { if (it == PlayerAction.TogglePause) toggles++ }, onSeek = {}) } }
        onNodeWithTag("screen.player").performTouchInput {
            swipe(Offset(width * 0.3f, height * 0.5f), Offset(width * 0.7f, height * 0.5f), durationMillis = 200)
        }
        assertEquals(0, toggles)
    }

    @Test
    fun tapOnVideoWithAMenuOpenOnlyClosesIt() = runComposeUiTest {
        var toggles = 0
        val menus = mutableListOf<Boolean>()
        val withTracks = playing.copy(
            player = playing.player.copy(
                subtitleTracks = listOf(Track(1, "English", "eng", "subrip", selected = false, external = false)),
            ),
        )
        setContent {
            JellyfinTheme {
                PlayerContent(
                    withTracks, surface = {},
                    onAction = { if (it == PlayerAction.TogglePause) toggles++ }, onSeek = {},
                    onMenuOpenChanged = { menus += it },
                )
            }
        }
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithTag("player.subtitle.off").assertExists()
        onNodeWithTag("screen.player").performTouchInput { click(center) }
        waitForIdle()
        assertEquals(0, toggles)
        assertEquals(false, menus.last())
        onNodeWithTag("player.subtitle.off").assertDoesNotExist()
    }

    @Test
    fun tapOnAControlDoesNotToggleExtra() = runComposeUiTest {
        var toggles = 0
        var closed = 0
        setContent {
            JellyfinTheme {
                PlayerContent(
                    playing, surface = {},
                    onAction = { if (it == PlayerAction.TogglePause) toggles++ else if (it == PlayerAction.Close) closed++ }, onSeek = {},
                )
            }
        }
        onNodeWithTag("player.close").performTouchInput { click(center) }
        assertEquals(1, closed)
        assertEquals(0, toggles)
        onNodeWithTag("player.playPause").performTouchInput { click(center) }
        assertEquals(1, toggles) // the button's own toggle, not a second one from the video underneath
    }

    @Test
    fun playPauseCallsBack() = runComposeUiTest {
        var toggles = 0
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = { if (it == PlayerAction.TogglePause) toggles++ }, onSeek = {}) } }
        onNodeWithTag("player.playPause").performClick()
        assertEquals(1, toggles)
    }

    @Test
    fun seekSliderSeeks() = runComposeUiTest {
        var seekedTo = -1L
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = {}, onSeek = { seekedTo = it }) } }
        onNodeWithTag("player.seek").performSemanticsAction(SemanticsActions.SetProgress) { assertEquals(true, it(3_360_000f)) }
        assertEquals(3_360_000L, seekedTo)
    }

    @Test
    fun closeCallsBack() = runComposeUiTest {
        var closed = 0
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = { if (it == PlayerAction.Close) closed++ }, onSeek = {}) } }
        onNodeWithTag("player.close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun hiddenControlsLeaveOnlyThePicture() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                PlayerContent(playing.copy(controlsVisible = false), surface = {}, onAction = {}, onSeek = {})
            }
        }
        onNodeWithTag("player.playPause").assertDoesNotExist()
        onNodeWithTag("player.close").assertDoesNotExist()
    }

    @Test
    fun subtitlesAreLiftedByTheHeightOfTheControlsWhileTheyShow() = runComposeUiTest {
        // The picture as wide as the window is, and as high: what the controls cover of the window they cover of the picture.
        fun DpSize.filled(ui: PlayerUi) = ui.copy(player = ui.player.copy(videoWidth = width.value.toInt(), videoHeight = height.value.toInt()))
        var window by mutableStateOf(DpSize(900.dp, 500.dp))
        var ui by mutableStateOf(window.filled(playing))
        val lifts = mutableListOf<Float>()
        setContent {
            JellyfinTheme { Box(Modifier.requiredSize(window)) { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}, onSubtitleLift = { lifts += it }) } }
        }
        waitForIdle()
        // The seek bar is the top of the controls.
        fun covered(): Float {
            val screen = onNodeWithTag("screen.player").getUnclippedBoundsInRoot()
            return (screen.bottom - onNodeWithTag("player.seek").getUnclippedBoundsInRoot().top) / (screen.bottom - screen.top)
        }
        val wide = lifts.last()
        assertTrue(wide > covered() && wide < covered() + 0.1f, "lifted by $wide, the controls cover ${covered()}")
        ui = ui.copy(controlsVisible = false)
        waitForIdle()
        assertEquals(0f, lifts.last())
        // A narrow window has two rows of buttons.
        window = DpSize(400.dp, 500.dp)
        ui = window.filled(playing)
        waitForIdle()
        val narrow = lifts.last()
        assertTrue(narrow > wide && narrow > covered(), "lifted by $narrow, the controls cover ${covered()}")
        // The same controls below a small picture in a black window cover nothing of it.
        ui = ui.copy(player = ui.player.copy(videoWidth = 400, videoHeight = 100))
        waitForIdle()
        assertEquals(0f, lifts.last())
        // An error takes the controls away.
        ui = window.filled(playing)
        waitForIdle()
        assertEquals(narrow, lifts.last())
        ui = ui.copy(error = "Playback failed")
        waitForIdle()
        assertEquals(0f, lifts.last())
    }

    @Test
    fun errorIsShownWithAWayBack() = runComposeUiTest {
        var closed = 0
        val failed = PlayerUi(title = "Test Movie", error = "Playback isn't supported on this device yet.")
        setContent { JellyfinTheme { PlayerContent(failed, surface = {}, onAction = { if (it == PlayerAction.Close) closed++ }, onSeek = {}) } }
        onNodeWithText("Playback isn't supported on this device yet.").assertExists()
        onNodeWithTag("player.playPause").assertDoesNotExist()
        onNodeWithTag("player.close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun keysTriggerActions() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = { actions += it }, onSeek = {}) } }
        waitForIdle()
        onNodeWithTag("screen.player").performKeyInput {
            pressKey(Key.Spacebar)
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionUp)
            pressKey(Key.F)
            pressKey(Key.Escape)
        }
        assertEquals(
            listOf(PlayerAction.TogglePause, PlayerAction.SeekBy(-10_000), PlayerAction.VolumeBy(5), PlayerAction.ToggleFullscreen, PlayerAction.Close),
            actions,
        )
    }

    @Test
    fun keysKeepWorkingWhenTheFocusedNextButtonIsDisabledBySwitching() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        var ui by mutableStateOf(playing.copy(isEpisode = true, previous = EpisodeLink("e1", "S1:E1"), next = EpisodeLink("e3", "S2:E1")))
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = { actions += it }, onSeek = {}) } }
        waitForIdle()
        onNodeWithTag("player.next").requestFocus()
        onNodeWithTag("player.next").assertIsFocused()
        // The switch clears both neighbours until the new episode has found its own.
        ui = ui.copy(previous = null, next = null)
        waitForIdle()
        onNodeWithTag("screen.player").assertIsFocused()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Spacebar) }
        assertEquals(listOf<PlayerAction>(PlayerAction.TogglePause), actions)
    }

    @Test
    fun aFocusedControlKeepsItsFocusWhenTheNeighboursLoad() = runComposeUiTest {
        var ui by mutableStateOf(playing.copy(isEpisode = true))
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}) } }
        waitForIdle()
        onNodeWithTag("player.playPause").requestFocus()
        ui = ui.copy(previous = EpisodeLink("e1", "S1:E1"), next = EpisodeLink("e3", "S2:E1"))
        waitForIdle()
        onNodeWithTag("player.playPause").assertIsFocused()
    }

    @Test
    fun aFocusedControlKeepsItsFocusWhenNextGoesAway() = runComposeUiTest {
        var ui by mutableStateOf(playing.copy(isEpisode = true, previous = EpisodeLink("e1", "S1:E1"), next = EpisodeLink("e3", "S2:E1")))
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}) } }
        waitForIdle()
        onNodeWithTag("player.fullscreen").requestFocus()
        ui = ui.copy(next = null) // for example the connection dropped and the next episode isn't downloaded
        waitForIdle()
        onNodeWithTag("player.fullscreen").assertIsFocused()
    }

    @Test
    fun shiftNAndShiftPGoToTheNextAndPreviousEpisode() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        setContent { JellyfinTheme { PlayerContent(playing, surface = {}, onAction = { actions += it }, onSeek = {}) } }
        waitForIdle()
        onNodeWithTag("screen.player").performKeyInput {
            keyDown(Key.ShiftLeft)
            pressKey(Key.N)
            pressKey(Key.P)
            keyUp(Key.ShiftLeft)
            pressKey(Key.N) // without Shift: nothing
        }
        assertEquals(listOf(PlayerAction.NextEpisode, PlayerAction.PreviousEpisode), actions)
    }

    @Test
    fun keysStillWorkAfterChoosingFromAMenu() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        val subtitles = mutableListOf<Int?>()
        val withTracks = playing.copy(
            player = playing.player.copy(subtitleTracks = listOf(Track(1, "English", "eng", "srt", selected = false, external = true))),
        )
        setContent {
            JellyfinTheme {
                PlayerContent(withTracks, surface = {}, onAction = { actions += it }, onSeek = {}, onSelectSubtitle = { subtitles += it })
            }
        }
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithTag("player.subtitle.1").performClick()
        waitForIdle()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Spacebar) }
        assertEquals(listOf<Int?>(1), subtitles)
        assertEquals(listOf<PlayerAction>(PlayerAction.TogglePause), actions)
    }

    @Test
    fun keysStillWorkAfterTheControlsHideWithFocusOnAControl() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        var ui by mutableStateOf(playing)
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = { actions += it }, onSeek = {}) } }
        onNodeWithTag("player.playPause").requestFocus() // as after Tab
        onNodeWithTag("player.playPause").assertIsFocused()
        ui = ui.copy(controlsVisible = false) // the controls hide while Play has focus
        waitForIdle()
        onNodeWithTag("screen.player").assertIsFocused()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Spacebar) }
        assertEquals(listOf<PlayerAction>(PlayerAction.TogglePause), actions)
    }

    @Test
    fun escapeInFullscreenLeavesFullscreen() = runComposeUiTest {
        val actions = mutableListOf<PlayerAction>()
        setContent { JellyfinTheme { PlayerContent(playing.copy(fullscreen = true), surface = {}, onAction = { actions += it }, onSeek = {}) } }
        waitForIdle()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Escape) }
        assertEquals(listOf<PlayerAction>(PlayerAction.ExitFullscreen), actions)
    }

    @Test
    fun movingTheMouseCountsAsActivityButHoveringStillDoesNot() = runComposeUiTest {
        var activity = 0
        setContent {
            JellyfinTheme {
                PlayerContent(playing.copy(controlsVisible = false), surface = {}, onAction = {}, onSeek = {}, onActivity = { activity++ })
            }
        }
        onNodeWithTag("screen.player").performMouseInput { moveTo(Offset(100f, 100f)) }
        val resting = activity
        onNodeWithTag("screen.player").performMouseInput { moveTo(Offset(140f, 120f)) }
        assertEquals(resting + 1, activity)
        onNodeWithTag("screen.player").performMouseInput { press(); release() }
        assertEquals(resting + 2, activity)
    }

    @Test
    fun loadingShowsASpinner() = runComposeUiTest {
        val loading = PlayerUi(title = "Test Movie", player = PlayerState(status = PlayerStatus.Loading))
        setContent { JellyfinTheme { PlayerContent(loading, surface = {}, onAction = {}, onSeek = {}) } }
        onNodeWithTag("player.loading").assertExists()
    }

    @Test
    fun anEndedEpisodeShowsASpinnerOnlyWhileTheNextOneIsLookedUp() = runComposeUiTest {
        var ui by mutableStateOf(playing.copy(player = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000), isEpisode = true))
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}) } }
        onNodeWithTag("player.loading").assertDoesNotExist()
        ui = ui.copy(waitsForNext = true)
        onNodeWithTag("player.loading").assertExists()
        onNodeWithTag("player.playPause").assertExists() // it can be played again meanwhile
    }
}

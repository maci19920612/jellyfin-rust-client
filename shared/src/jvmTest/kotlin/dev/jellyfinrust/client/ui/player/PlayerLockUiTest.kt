package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.platform.DeviceLevel
import dev.jellyfinrust.client.platform.ScreenBrightness
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PlayerLockUiTest {
    private val levels = mutableListOf<Float>()
    private val swipeLevels = SwipeLevels(
        object : ScreenBrightness {
            override fun get() = 0.5f
            override fun set(level: Float) = level.also { levels += it }
            override fun reset() = Unit
        },
        object : DeviceLevel {
            override fun get() = 0.5f
            override fun set(level: Float) = level.also { levels += it }
        },
    )
    private val actions = mutableListOf<PlayerAction>()
    private val swiping = mutableListOf<Boolean>()
    private var ui by mutableStateOf(
        PlayerUi(title = "Test Movie", player = PlayerState(status = PlayerStatus.Playing, positionMs = 60_000, durationMs = 600_000)),
    )

    private fun ComposeUiTest.show() = setContent {
        JellyfinTheme {
            CompositionLocalProvider(LocalGestureInsets provides WindowInsets(0)) {
                PlayerContent(
                    ui, surface = {}, onAction = { actions += it }, onSeek = {},
                    // As the model does.
                    onActivity = { ui = ui.copy(controlsVisible = true) },
                    swipeLevels = swipeLevels,
                    onLevelSwipe = { swiping += it },
                    onLock = { ui = ui.copy(locked = it, controlsVisible = true) },
                )
            }
        }
    }

    private fun ComposeUiTest.showLocked() {
        show()
        onNodeWithTag("player.lock").performClick()
        waitForIdle()
        assertTrue(ui.locked)
    }

    private fun ComposeUiTest.tap(x: Float = 0.3f, y: Float = 0.5f) {
        onNodeWithTag("screen.player").performTouchInput { click(Offset(width * x, height * y)) }
        waitForIdle()
    }

    /** Whether it can be seen; for screen readers it is always there. The picture is black in these tests. */
    private fun ComposeUiTest.unlockIsSeen(): Boolean {
        val pixels = onNodeWithTag("player.unlock").captureToImage().toPixelMap()
        return (0 until pixels.width).any { x -> (0 until pixels.height).any { y -> pixels[x, y].red > 0.5f } }
    }

    private fun ComposeUiTest.assertNoControls() {
        for (tag in listOf("player.playPause", "player.close", "player.lock", "player.seek")) onNodeWithTag(tag).assertDoesNotExist()
    }

    @Test
    fun theLockButtonHidesTheControlsAndTheUnlockButtonBringsThemBack() = runComposeUiTest {
        showLocked()
        assertNoControls()
        assertFalse(unlockIsSeen())
        tap()
        assertTrue(unlockIsSeen())
        assertNoControls()
        onNodeWithTag("player.unlock").performTouchInput { click() }
        waitForIdle()
        assertFalse(ui.locked)
        onNodeWithTag("player.playPause").assertExists()
        onNodeWithTag("player.unlock").assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }

    @Test
    fun theUnlockButtonHidesAgainAfterThreeSecondsFromTheLastTap() = runComposeUiTest {
        showLocked()
        mainClock.autoAdvance = false
        fun tapNow() {
            onNodeWithTag("screen.player").performTouchInput { click(Offset(width * 0.3f, height * 0.5f)) }
            mainClock.advanceTimeByFrame()
        }
        tapNow()
        mainClock.advanceTimeBy(2_500)
        assertTrue(unlockIsSeen())
        tapNow()
        mainClock.advanceTimeBy(2_500)
        assertTrue(unlockIsSeen())
        mainClock.advanceTimeBy(700)
        assertFalse(unlockIsSeen())
        assertTrue(ui.locked)
    }

    @Test
    fun aTapWhereTheHiddenUnlockButtonIsOnlyShowsIt() = runComposeUiTest {
        showLocked()
        onNodeWithTag("player.unlock").performTouchInput { click() }
        waitForIdle()
        assertTrue(ui.locked)
        assertTrue(unlockIsSeen())
    }

    @Test
    fun tapsAndSwipesDoNothing() = runComposeUiTest {
        showLocked()
        tap()
        tap(x = 0.5f, y = 0.95f) // where the play button is
        tap(x = 0.03f, y = 0.05f) // where the close button is
        for (x in listOf(0.25f, 0.75f)) {
            onNodeWithTag("screen.player").performTouchInput { swipe(Offset(width * x, height * 0.7f), Offset(width * x, height * 0.3f), 200) }
        }
        waitForIdle()
        assertTrue(ui.locked)
        assertTrue(actions.isEmpty())
        assertTrue(levels.isEmpty())
        onNodeWithTag("player.level").assertDoesNotExist()
    }

    @Test
    fun aSwipeDoesNotShowTheUnlockButton() = runComposeUiTest {
        showLocked()
        onNodeWithTag("screen.player").performTouchInput { swipe(Offset(width * 0.25f, height * 0.7f), Offset(width * 0.25f, height * 0.3f), 200) }
        waitForIdle()
        assertFalse(unlockIsSeen())
    }

    @Test
    fun aSwipeThatBeginsOnTheUnlockButtonDoesNotUnlock() = runComposeUiTest {
        showLocked()
        tap()
        onNodeWithTag("player.unlock").performTouchInput { swipe(center, Offset(centerX, -height.toFloat()), 200) }
        waitForIdle()
        assertTrue(ui.locked)
    }

    @Test
    fun aTapCountsWhileAnotherFingerRestsOnThePicture() = runComposeUiTest {
        showLocked()
        onNodeWithTag("screen.player").performTouchInput {
            down(1, Offset(width * 0.1f, height * 0.5f))
            down(2, Offset(width * 0.6f, height * 0.5f))
            up(2)
        }
        waitForIdle()
        assertTrue(unlockIsSeen())
        onNodeWithTag("player.unlock").performTouchInput {
            down(2, center)
            up(2)
        }
        waitForIdle()
        assertFalse(ui.locked)
    }

    @Test
    fun theLockButtonIsNotWhereSwipesBegin() = runComposeUiTest {
        show()
        // Twice: the first swipe's touch shows the controls, and the second one begins among them.
        repeat(2) {
            levels.clear()
            onNodeWithTag("screen.player").performTouchInput { swipe(Offset(width - 40f, height * 0.6f), Offset(width - 40f, height * 0.4f), 200) }
            waitForIdle()
            assertTrue(levels.isNotEmpty())
        }
        assertFalse(ui.locked)
    }

    @Test
    fun aLongTitleLeavesRoomForTheLockButton() = runComposeUiTest {
        ui = ui.copy(title = "A long title ".repeat(30).trim())
        show()
        val title = onNodeWithText(ui.title).getUnclippedBoundsInRoot()
        assertTrue(title.right <= onNodeWithTag("player.lock").getUnclippedBoundsInRoot().left)
    }

    @Test
    fun aFingerThatWasOnThePictureBeforeTheLockDoesNothingAfterIt() = runComposeUiTest {
        show()
        onNodeWithTag("screen.player").performTouchInput { down(1, Offset(width * 0.25f, height * 0.5f)) }
        ui = ui.copy(locked = true)
        waitForIdle()
        onNodeWithTag("screen.player").performTouchInput { up(1) }
        waitForIdle()
        assertTrue(actions.isEmpty())
    }

    @Test
    fun aSwipeOnItsWayEndsWithTheLock() = runComposeUiTest {
        show()
        onNodeWithTag("screen.player").performTouchInput {
            down(Offset(width * 0.25f, height * 0.5f))
            repeat(10) { moveBy(Offset(0f, -height * 0.02f)) }
        }
        assertTrue(levels.isNotEmpty())
        ui = ui.copy(locked = true)
        waitForIdle()
        levels.clear()
        onNodeWithTag("screen.player").performTouchInput {
            repeat(10) { moveBy(Offset(0f, -height * 0.02f)) }
            up()
        }
        waitForIdle()
        assertTrue(levels.isEmpty())
        assertTrue(actions.isEmpty())
    }

    @Test
    fun controlsThatASwipeHidStayAwayWhenItEndsWithTheLockAndAllWorksAfterUnlocking() = runComposeUiTest {
        show()
        fun swipeUp() = onNodeWithTag("screen.player").performTouchInput {
            down(Offset(width * 0.25f, height * 0.5f))
            repeat(10) { moveBy(Offset(0f, -height * 0.02f)) }
        }
        swipeUp()
        onNodeWithTag("player.level").assertExists()
        ui = ui.copy(locked = true, controlsVisible = true)
        waitForIdle()
        assertEquals(listOf(true, false), swiping)
        mainClock.advanceTimeBy(1_000)
        onNodeWithTag("player.level").assertDoesNotExist() // with the finger still down
        assertNoControls()
        onNodeWithTag("screen.player").performTouchInput { up() }
        waitForIdle()
        assertNoControls()
        tap()
        assertTrue(unlockIsSeen())
        assertNoControls()
        onNodeWithTag("player.unlock").performTouchInput { click() }
        waitForIdle()
        onNodeWithTag("player.playPause").assertExists()
        levels.clear()
        swipeUp()
        assertTrue(levels.isNotEmpty())
        assertNoControls()
        onNodeWithTag("screen.player").performTouchInput { up() }
        onNodeWithTag("player.playPause").assertExists()
        assertTrue(actions.isEmpty())
    }

    @Test
    fun theLockButtonGoesWithTheOtherControlsDuringASwipe() = runComposeUiTest {
        show()
        onNodeWithTag("screen.player").performTouchInput {
            down(Offset(width * 0.75f, height * 0.5f))
            repeat(10) { moveBy(Offset(0f, -height * 0.02f)) }
        }
        onNodeWithTag("player.lock").assertDoesNotExist()
        onNodeWithTag("screen.player").performTouchInput { up() }
        onNodeWithTag("player.lock").assertExists()
    }

    @Test
    fun aFingerOnALockedPlayerShowsTheUnlockButtonWhenItIsLifted() = runComposeUiTest {
        showLocked()
        ui = ui.copy(controlsVisible = false) // as after their time
        waitForIdle()
        onNodeWithTag("screen.player").performTouchInput { down(Offset(width * 0.3f, height * 0.5f)) }
        waitForIdle()
        assertFalse(unlockIsSeen())
        assertNoControls()
        onNodeWithTag("screen.player").performTouchInput { up() }
        waitForIdle()
        assertTrue(unlockIsSeen())
        assertNoControls()
    }

    @Test
    fun keysDoNothingButShowTheUnlockButtonWhichEnterPresses() = runComposeUiTest {
        showLocked()
        for (key in listOf(Key.Spacebar, Key.DirectionLeft, Key.DirectionUp, Key.F, Key.Escape)) onNodeWithTag("screen.player").performKeyInput { pressKey(key) }
        waitForIdle()
        assertTrue(actions.isEmpty())
        assertTrue(ui.locked)
        assertTrue(unlockIsSeen())
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertFalse(ui.locked)
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Spacebar) }
        assertEquals(listOf<PlayerAction>(PlayerAction.TogglePause), actions)
    }

    @Test
    fun enterFirstShowsTheUnlockButton() = runComposeUiTest {
        showLocked()
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertTrue(ui.locked)
        assertTrue(unlockIsSeen())
    }

    @Test
    fun theKeyboardAloneLocksAndUnlocks() = runComposeUiTest {
        show()
        onNodeWithTag("player.lock").requestFocus()
        onNodeWithTag("player.lock").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertTrue(ui.locked)
        assertFalse(unlockIsSeen(), "the Enter that locks is not also a press on the locked player")
        // The focused button is gone: the keys must go to the player.
        repeat(2) {
            onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
        }
        assertFalse(ui.locked)
    }

    @Test
    fun holdingEnterDownIsOnePress() = runComposeUiTest {
        showLocked()
        onNodeWithTag("screen.player").performKeyInput {
            keyDown(Key.Enter)
            advanceEventTime(2_000) // it repeats meanwhile
            keyUp(Key.Enter)
        }
        waitForIdle()
        assertTrue(ui.locked)
        assertTrue(unlockIsSeen())
    }

    @Test
    fun theVolumeAndMediaKeysAreLeftToTheSystem() = runComposeUiTest {
        val passedOn = mutableListOf<Key>()
        setContent {
            Box(Modifier.onKeyEvent { if (it.type == KeyEventType.KeyDown) passedOn += it.key; false }) {
                JellyfinTheme { PlayerContent(ui.copy(locked = true), surface = {}, onAction = { actions += it }, onSeek = {}) }
            }
        }
        val keys = listOf(Key.VolumeUp, Key.VolumeDown, Key.VolumeMute, Key.MediaPlayPause)
        for (key in keys) onNodeWithTag("screen.player").performKeyInput { pressKey(key) }
        waitForIdle()
        assertEquals(keys, passedOn)
        assertFalse(unlockIsSeen())
    }

    @Test
    fun aButtonThatHidesUnderTheFingerStillUnlocksAndOneThatComesDoesNot() = runComposeUiTest {
        showLocked()
        mainClock.autoAdvance = false
        fun onButton(block: TouchInjectionScope.() -> Unit) = onNodeWithTag("player.unlock").performTouchInput(block)
        onButton { down(center) }
        ui = ui.copy(player = ui.player.copy(status = PlayerStatus.Ended)) // shows it
        mainClock.advanceTimeBy(1_000)
        assertTrue(unlockIsSeen())
        onButton { up() }
        mainClock.advanceTimeByFrame()
        assertTrue(ui.locked)
        ui = ui.copy(player = ui.player.copy(status = PlayerStatus.Playing))
        mainClock.advanceTimeByFrame()
        assertTrue(unlockIsSeen())
        onButton { down(center) }
        mainClock.advanceTimeBy(3_500)
        assertFalse(unlockIsSeen())
        onButton { up() }
        mainClock.advanceTimeByFrame()
        assertFalse(ui.locked)
    }

    @Test
    fun theUnlockButtonStaysLongerForThoseWhoNeedMoreTime() = runComposeUiTest {
        val slow = object : AccessibilityManager {
            override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean) = 10_000L
        }
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalAccessibilityManager provides slow) { PlayerLockLayer(remember { PlayerLock() }, ended = false, onUnlock = {}) }
            }
        }
        mainClock.autoAdvance = false
        onNodeWithTag("player.unlock").performTouchInput { click() }
        mainClock.advanceTimeBy(9_000)
        assertTrue(unlockIsSeen())
        mainClock.advanceTimeBy(1_500)
        assertFalse(unlockIsSeen())
    }

    @Test
    fun aMouseClickShowsTheUnlockButtonAndAClickOnItUnlocks() = runComposeUiTest {
        showLocked()
        onNodeWithTag("screen.player").performMouseInput { click(Offset(width * 0.3f, height * 0.5f)) }
        waitForIdle()
        assertTrue(ui.locked)
        assertTrue(unlockIsSeen())
        onNodeWithTag("player.unlock").performMouseInput { click() }
        waitForIdle()
        assertFalse(ui.locked)
        assertTrue(actions.isEmpty())
    }

    @Test
    fun aScreenReaderFindsTheUnlockButtonAlsoWhileItIsHidden() = runComposeUiTest {
        showLocked()
        assertFalse(unlockIsSeen())
        onNodeWithTag("player.unlock")
            .assertContentDescriptionEquals("Unlock the player")
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertFalse(ui.locked)
        onNodeWithTag("player.lock").assertContentDescriptionEquals("Lock the player").assertHasClickAction()
    }

    @Test
    fun aPauseFromElsewhereAndTheNextEpisodeDoNotShowTheControls() = runComposeUiTest {
        showLocked()
        ui = ui.copy(player = ui.player.copy(status = PlayerStatus.Paused), controlsVisible = true)
        waitForIdle()
        assertNoControls()
        ui = ui.copy(title = "Next", isEpisode = true, player = ui.player.copy(status = PlayerStatus.Loading))
        waitForIdle()
        assertNoControls()
        onNodeWithTag("player.unlock").assertExists()
    }

    @Test
    fun anErrorCanBeLeftAndTheLockGoesOnIfPlaybackDoes() = runComposeUiTest {
        showLocked()
        ui = ui.copy(error = "Couldn't play this file.")
        waitForIdle()
        onNodeWithTag("player.unlock").assertDoesNotExist()
        onNodeWithTag("player.close").performTouchInput { click() }
        onNodeWithTag("screen.player").performKeyInput { pressKey(Key.Escape) }
        assertEquals(listOf<PlayerAction>(PlayerAction.Close, PlayerAction.Close), actions)
        ui = ui.copy(error = null)
        waitForIdle()
        assertNoControls()
        onNodeWithTag("player.unlock").assertExists()
    }

    @Test
    fun theUnlockButtonStaysWhenPlaybackHasEnded() = runComposeUiTest {
        showLocked()
        mainClock.autoAdvance = false
        ui = ui.copy(player = ui.player.copy(status = PlayerStatus.Ended))
        mainClock.advanceTimeBy(300)
        assertFalse(unlockIsSeen(), "not for the moment between two episodes")
        mainClock.advanceTimeBy(10_000)
        assertTrue(unlockIsSeen())
        ui = ui.copy(player = ui.player.copy(status = PlayerStatus.Playing))
        mainClock.advanceTimeBy(3_500)
        assertFalse(unlockIsSeen())
    }

    @Test
    fun theSystemsBackIsTakenWhileLocked() = runComposeUiTest {
        var handler: Pair<Boolean, () -> Unit>? = null
        var unlocked = 0
        setContent {
            JellyfinTheme { PlayerLockLayer(remember { PlayerLock() }, ended = false, onUnlock = { unlocked++ }) { enabled, onBack -> handler = enabled to onBack } }
        }
        waitForIdle()
        assertEquals(true, handler?.first)
        handler!!.second()
        waitForIdle()
        assertEquals(0, unlocked)
        assertFalse(unlockIsSeen())
    }

    @Test
    fun theScreenLocksItsModel() = runComposeUiTest {
        val quiet = object : PlaybackReporting {
            override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) = Unit
            override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
            override fun end(positionMs: Long, durationMs: Long, ended: Boolean) = Unit
        }
        val resolved = ResolvedPlayback(movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/v"), emptyList(), 0, "ms1")
        val model = PlayerModel("m1", PlaybackResolver { resolved }, { FakeVideoPlayer() }, quiet, context = Dispatchers.Unconfined, io = Dispatchers.Unconfined)
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> }, onClose = {}) } }
        onNodeWithTag("player.lock").performClick()
        waitForIdle()
        assertTrue(model.ui.value.locked)
        assertNoControls()
        onNodeWithTag("player.unlock").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertFalse(model.ui.value.locked)
        onNodeWithTag("player.playPause").assertExists()
        model.dispose()
    }
}

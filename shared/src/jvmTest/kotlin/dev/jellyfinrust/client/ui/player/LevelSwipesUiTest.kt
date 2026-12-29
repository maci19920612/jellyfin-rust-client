package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import dev.jellyfinrust.client.platform.DeviceLevel
import dev.jellyfinrust.client.platform.ScreenBrightness
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import dev.jellyfinrust.client.ui.theme.JfColors
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LevelSwipesUiTest {
    private class FakeBrightness(var level: Float = 0.5f) : ScreenBrightness {
        var sets = 0
        var resets = 0
        override fun get() = level
        override fun set(level: Float): Float {
            sets++
            this.level = level
            return level
        }
        override fun reset() { resets++ }
    }

    /** As a device's volume: a few steps only. */
    private class FakeVolume(var step: Int = 5, val steps: Int = 10) : DeviceLevel {
        override fun get() = step / steps.toFloat()
        override fun set(level: Float): Float {
            step = (level * steps).roundToInt()
            return get()
        }
    }

    private val brightness = FakeBrightness()
    private val volume = FakeVolume()
    private val actions = mutableListOf<PlayerAction>()
    private val ownVolumes = mutableListOf<Int>()
    private val seeks = mutableListOf<Long>()
    private var ui by mutableStateOf(
        PlayerUi(title = "Test Movie", player = PlayerState(status = PlayerStatus.Playing, positionMs = 60_000, durationMs = 600_000, volume = 40)),
    )
    private var shown by mutableStateOf(true)
    private var activity = 0
    private val swiping = mutableListOf<Boolean>()
    private val lifts = mutableListOf<Float>()

    private fun ComposeUiTest.show(deviceVolume: DeviceLevel? = volume, edges: WindowInsets = WindowInsets(0), modifier: Modifier = Modifier) {
        val levels = SwipeLevels(brightness, deviceVolume)
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalGestureInsets provides edges) {
                    if (shown) Box(modifier) {
                        PlayerContent(
                            ui, surface = {}, onAction = { actions += it }, onSeek = { seeks += it }, onVolume = { ownVolumes += it },
                            onActivity = {
                                activity++
                                ui = ui.copy(controlsVisible = true)
                            },
                            onLevelSwipe = { swiping += it },
                            onSubtitleLift = { lifts += it },
                            swipeLevels = levels,
                        )
                    }
                }
            }
        }
    }

    /** A finger put down at [x], [y] (parts of the screen) that goes [by] of the height up, and stays down. */
    private fun TouchInjectionScope.dragUp(x: Float, by: Float, y: Float = 0.5f) {
        down(Offset(width * x, height * y))
        repeat(20) { moveBy(Offset(0f, -height * by / 20)) }
    }

    private fun ComposeUiTest.touch(block: TouchInjectionScope.() -> Unit) = onNodeWithTag("screen.player").performTouchInput(block)

    @Test
    fun aSwipeOnTheLeftHalfChangesTheBrightnessAndShowsIt() = runComposeUiTest {
        show()
        touch { dragUp(x = 0.25f, by = 0.3f) }
        // About the height of the screen for the whole range, less the distance that makes it a swipe.
        assertEquals(0.8f, brightness.level, 0.05f)
        onNodeWithTag("player.level").assertContentDescriptionEquals("Brightness ${(brightness.level * 100).roundToInt()}%")
        touch { repeat(20) { moveBy(Offset(0f, height * 0.4f / 20)) } }
        assertEquals(0.4f, brightness.level, 0.05f)
        assertEquals(5, volume.step)
        touch { up() }
        mainClock.advanceTimeBy(2_000)
        onNodeWithTag("player.level").assertDoesNotExist()
        assertTrue(actions.isEmpty(), "a swipe is not a tap")
    }

    @Test
    fun theSubtitlesAreDownWhileASwipeOrTheLockHidesTheControls() = runComposeUiTest {
        show()
        waitForIdle()
        val raised = lifts.last()
        assertTrue(raised > 0f, "the controls show")
        touch { dragUp(x = 0.25f, by = 0.3f) }
        waitForIdle()
        onNodeWithTag("player.seek").assertDoesNotExist()
        assertEquals(0f, lifts.last(), "during the swipe")
        touch { up() }
        waitForIdle()
        onNodeWithTag("player.seek").assertExists()
        assertEquals(raised, lifts.last(), "after the swipe")
        ui = ui.copy(locked = true)
        waitForIdle()
        assertEquals(0f, lifts.last(), "locked")
        ui = ui.copy(locked = false)
        waitForIdle()
        assertEquals(raised, lifts.last(), "unlocked")
    }

    @Test
    fun aSwipeOnTheRightHalfChangesTheDevicesVolumeAndShowsTheStepItIsAt() = runComposeUiTest {
        show()
        touch { dragUp(x = 0.75f, by = 0.28f) }
        assertEquals(8, volume.step)
        onNodeWithTag("player.level").assertContentDescriptionEquals("Volume 80%")
        touch { up() }
        assertEquals(0, brightness.sets)
        assertTrue(ownVolumes.isEmpty())
        assertTrue(actions.isEmpty())
    }

    @Test
    fun whereTheDevicesVolumeCannotBeSetThePlayersOwnIs() = runComposeUiTest {
        show(deviceVolume = null)
        touch {
            dragUp(x = 0.75f, by = 0.3f)
            up()
        }
        assertEquals(41, ownVolumes.first())
        assertEquals(70f, ownVolumes.last().toFloat(), 5f)
        assertEquals(ownVolumes.distinct(), ownVolumes, "each level is set once")
        onNodeWithTag("player.level").assertContentDescriptionEquals("Volume ${ownVolumes.last()}%")
    }

    @Test
    fun pastTheEndTurningRoundWorksAtOnce() = runComposeUiTest {
        brightness.level = 0.9f
        show()
        touch { dragUp(x = 0.25f, by = 0.4f) }
        assertEquals(1f, brightness.level)
        touch { repeat(10) { moveBy(Offset(0f, height * 0.2f / 10)) } }
        assertEquals(0.8f, brightness.level, 0.02f)
        touch { up() }
    }

    @Test
    fun swipingTheVolumeUpUnmutesOnce() = runComposeUiTest {
        ui = ui.copy(player = ui.player.copy(muted = true))
        show()
        touch {
            dragUp(x = 0.75f, by = -0.2f)
            up()
        }
        assertTrue(actions.isEmpty(), "down leaves it muted")
        touch {
            dragUp(x = 0.75f, by = 0.2f)
            up()
        }
        assertEquals(listOf<PlayerAction>(PlayerAction.ToggleMute), actions)
    }

    @Test
    fun swipingUpUnmutesAlsoAtFullVolume() = runComposeUiTest {
        ui = ui.copy(player = ui.player.copy(muted = true, volume = 100))
        show(deviceVolume = null)
        touch {
            dragUp(x = 0.75f, by = 0.2f)
            up()
        }
        assertEquals(listOf<PlayerAction>(PlayerAction.ToggleMute), actions)
    }

    @Test
    fun theIndicatorGoesAlsoAfterAFlickWithinOneFrame() = runComposeUiTest {
        show()
        mainClock.advanceTimeBy(2_000) // the hiding of the beginning is over
        touch {
            down(Offset(width * 0.25f, height * 0.5f))
            moveBy(Offset(0f, -40f), delayMillis = 0)
            up()
        }
        onNodeWithTag("player.level").assertExists()
        mainClock.advanceTimeBy(5_000)
        onNodeWithTag("player.level").assertDoesNotExist()
    }

    @Test
    fun tapsAndDragsToTheSideAreNoSwipes() = runComposeUiTest {
        show()
        touch { swipe(Offset(width * 0.2f, height * 0.5f), Offset(width * 0.8f, height * 0.4f), durationMillis = 200) }
        assertTrue(actions.isEmpty())
        // Also one that turns up after it began to the side.
        touch {
            down(Offset(width * 0.2f, height * 0.5f))
            repeat(5) { moveBy(Offset(20f, 0f)) }
            repeat(5) { moveBy(Offset(0f, -40f)) }
            up()
        }
        touch { click(Offset(width * 0.25f, height * 0.5f)) }
        touch { click(Offset(width * 0.75f, height * 0.5f)) }
        assertEquals(listOf<PlayerAction>(PlayerAction.TogglePause, PlayerAction.TogglePause), actions)
        assertEquals(0, brightness.sets)
        assertEquals(5, volume.step)
        onNodeWithTag("player.level").assertDoesNotExist()
    }

    @Test
    fun aTapOnHiddenControlsStillOnlyShowsThem() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false)
        show()
        touch { click(Offset(width * 0.25f, height * 0.5f)) }
        assertTrue(actions.isEmpty())
        onNodeWithTag("player.playPause").assertExists()
    }

    @Test
    fun twoFingersAreNoSwipe() = runComposeUiTest {
        show()
        touch {
            down(0, Offset(width * 0.2f, height * 0.5f))
            down(1, Offset(width * 0.3f, height * 0.5f))
            repeat(10) {
                updatePointerBy(0, Offset(0f, -20f))
                updatePointerBy(1, Offset(0f, 20f))
                move()
            }
            up(0)
            up(1)
        }
        assertEquals(0, brightness.sets)
    }

    @Test
    fun aMouseDragDoesNothing() = runComposeUiTest {
        show()
        onNodeWithTag("screen.player").performMouseInput {
            moveTo(Offset(width * 0.25f, height * 0.5f))
            press()
            repeat(10) { moveBy(Offset(0f, -20f)) }
            release()
        }
        assertEquals(0, brightness.sets)
        assertTrue(actions.isEmpty())
    }

    @Test
    fun aDragThatBeginsAtAnEdgeIsTheSystemsAndATapThereStillATap() = runComposeUiTest {
        show(edges = WindowInsets(left = 60, top = 100, right = 60, bottom = 100))
        fun drag(from: TouchInjectionScope.() -> Offset, dy: Float) = touch {
            down(from())
            repeat(20) { moveBy(Offset(0f, dy)) }
            up()
        }
        drag({ Offset(50f, height * 0.5f) }, -10f)
        drag({ Offset(width - 50f, height * 0.5f) }, -10f)
        drag({ Offset(width * 0.25f, 90f) }, 10f)
        assertEquals(0, brightness.sets)
        assertEquals(5, volume.step)
        assertTrue(actions.isEmpty())
        drag({ Offset(70f, height * 0.5f) }, -10f)
        assertTrue(brightness.sets > 0, "just inside")
        touch { click(Offset(50f, height * 0.5f)) }
        assertEquals(listOf<PlayerAction>(PlayerAction.TogglePause), actions)
    }

    @Test
    fun theEdgesAreKeptAlsoWhereTheSystemTellsOfNone() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false) // the title bar would take the touch
        show()
        touch {
            down(Offset(width * 0.25f, 10.dp.toPx()))
            repeat(20) { moveBy(Offset(0f, 10f)) }
            up()
        }
        assertEquals(0, brightness.sets)
    }

    @Test
    fun aDragOnTheSeekBarOnlySeeks() = runComposeUiTest {
        show()
        onNodeWithTag("player.seek").performTouchInput {
            swipe(Offset(width * 0.2f, centerY), Offset(width * 0.8f, centerY - 60f), durationMillis = 300)
        }
        assertEquals(1, seeks.size)
        assertEquals(0, brightness.sets)
        assertEquals(5, volume.step)
    }

    @Test
    fun theBrightnessGoesBackWhenThePlayerLeavesAndNotBefore() = runComposeUiTest {
        show()
        touch {
            dragUp(x = 0.25f, by = 0.3f)
            up()
        }
        ui = ui.copy(title = "Next", controlsVisible = false)
        waitForIdle()
        ui = ui.copy(error = "It broke")
        waitForIdle()
        assertEquals(0, brightness.resets)
        shown = false
        waitForIdle()
        assertEquals(1, brightness.resets)
    }

    @Test
    fun switchedOffNothingIsTakenAndASwipeOnItsWayEnds() = runComposeUiTest {
        show()
        touch { dragUp(x = 0.25f, by = 0.2f) }
        val before = brightness.level
        ui = ui.copy(error = "It broke") // the player switches the swipes off then
        waitForIdle()
        touch {
            repeat(5) { moveBy(Offset(0f, -20f)) }
            up()
            dragUp(x = 0.75f, by = 0.2f)
            up()
        }
        assertEquals(before, brightness.level)
        assertEquals(5, volume.step)
        assertEquals(0, brightness.resets, "the brightness stays")
        mainClock.advanceTimeBy(2_000)
        onNodeWithTag("player.level").assertDoesNotExist()
    }

    @Test
    fun withoutLevelsThereAreNoSwipes() = runComposeUiTest {
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = { actions += it }, onSeek = {}, onVolume = { ownVolumes += it }) } }
        touch {
            dragUp(x = 0.75f, by = 0.3f)
            up()
        }
        assertTrue(ownVolumes.isEmpty())
        onNodeWithTag("player.level").assertDoesNotExist()
    }

    @Test
    fun theLevelShowsOnTheSideOfTheSwipeHalfwayUp() = runComposeUiTest {
        show(modifier = Modifier.size(800.dp, 400.dp))
        touch { dragUp(x = 0.4f, by = 0.2f) }
        val left = onNodeWithTag("player.level").getUnclippedBoundsInRoot()
        assertEquals(24f, left.left.value, 1f)
        assertEquals(40f, left.width.value, 1f)
        assertEquals(188f, left.height.value, 1f)
        assertEquals(200f, (left.top + left.bottom).value / 2, 1f)
        touch {
            up()
            dragUp(x = 0.6f, by = 0.2f)
        }
        val right = onNodeWithTag("player.level").getUnclippedBoundsInRoot()
        assertEquals(800f - 24f, right.right.value, 1f)
        assertEquals(left.top.value, right.top.value, 1f)
        touch { up() }
    }

    @Test
    fun inALowWindowTheLevelIsLowerAndNotCutOff() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false) // they would cover all of it
        show(modifier = Modifier.size(400.dp, 150.dp))
        touch { dragUp(x = 0.25f, by = 0.2f) }
        val pill = onNodeWithTag("player.level").getUnclippedBoundsInRoot()
        assertEquals(16f, pill.top.value, 1f)
        assertEquals(150f - 16f, pill.bottom.value, 1f)
        touch { up() }
    }

    @Test
    fun theColourFillsTheWholeWidthFromTheBottomUpToTheLevel() = runComposeUiTest {
        show()
        touch { dragUp(x = 0.75f, by = -0.18f) }
        assertEquals(3, volume.step)
        val pixels = onNodeWithTag("player.level").captureToImage().toPixelMap()
        fun filled(x: Float, up: Float) = pixels[(pixels.width * x).toInt(), (pixels.height * (1 - up)).toInt()] == JfColors.Accent
        for (x in listOf(0.03f, 0.5f, 0.97f)) {
            assertTrue(filled(x, up = 0.28f), "at $x")
            assertFalse(filled(x, up = 0.33f), "at $x")
        }
        touch { up() }
    }

    @Test
    fun belowItsIconTheIndicatorHoldsNothingButTheColour() = runComposeUiTest {
        show()
        touch { dragUp(x = 0.75f, by = -0.18f) }
        val pixels = onNodeWithTag("player.level").captureToImage().toPixelMap()
        fun whites(rows: IntRange) = rows.sumOf { y -> (0 until pixels.width).count { x -> pixels[x, y].run { minOf(red, green, blue) } > 0.7f } }
        val belowTheIcon = with(density) { 36.dp.roundToPx() }
        assertTrue(whites(0 until belowTheIcon) > 0, "the icon is white")
        assertEquals(0, whites(belowTheIcon until pixels.height), "no text: the semantics of the indicator would hide it from a test")
        touch { up() }
    }

    @Test
    fun theIconFollowsTheLevel() {
        fun volume(percent: Int, muted: Boolean = false) = levelIcon(brightness = false, percent, muted)
        assertEquals(AppIcons.VolumeOff, volume(0))
        assertEquals(AppIcons.VolumeDown, volume(1))
        assertEquals(AppIcons.VolumeDown, volume(50))
        assertEquals(AppIcons.VolumeUp, volume(51))
        assertEquals(AppIcons.VolumeUp, volume(100))
        assertEquals(AppIcons.VolumeOff, volume(100, muted = true))
        fun brightness(percent: Int) = levelIcon(brightness = true, percent, muted = true) // which is the sound's only
        assertEquals(AppIcons.BrightnessLow, brightness(0))
        assertEquals(AppIcons.BrightnessLow, brightness(33))
        assertEquals(AppIcons.BrightnessMedium, brightness(34))
        assertEquals(AppIcons.BrightnessMedium, brightness(66))
        assertEquals(AppIcons.BrightnessHigh, brightness(67))
        assertEquals(AppIcons.BrightnessHigh, brightness(100))
    }

    @Test
    fun theControlsGoDuringASwipeAndComeBackAfterIt() = runComposeUiTest {
        show()
        onNodeWithTag("player.playPause").assertExists()
        touch { dragUp(x = 0.25f, by = 0.2f) }
        onNodeWithTag("player.playPause").assertDoesNotExist()
        onNodeWithTag("player.close").assertDoesNotExist()
        assertEquals(listOf(true), swiping)
        touch { up() }
        onNodeWithTag("player.playPause").assertExists()
        assertEquals(listOf(true, false), swiping)
    }

    @Test
    fun hiddenControlsStayHiddenThroughASwipe() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false)
        show()
        touch { down(Offset(width * 0.25f, height * 0.5f)) }
        assertEquals(0, activity, "not before it is known what the touch is")
        touch { repeat(20) { moveBy(Offset(0f, -height * 0.01f)) } }
        touch { up() }
        assertTrue(brightness.sets > 0)
        assertEquals(0, activity)
        onNodeWithTag("player.playPause").assertDoesNotExist()
        touch { click(Offset(width * 0.25f, height * 0.5f)) }
        onNodeWithTag("player.playPause").assertExists()
        assertTrue(actions.isEmpty())
    }

    @Test
    fun aDragToTheSideAndTwoFingersStillShowHiddenControls() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false)
        show()
        touch {
            down(Offset(width * 0.25f, height * 0.5f))
            repeat(5) { moveBy(Offset(20f, 0f)) }
        }
        onNodeWithTag("player.playPause").assertExists()
        touch { up() }
        ui = ui.copy(controlsVisible = false)
        waitForIdle()
        touch {
            down(0, Offset(width * 0.25f, height * 0.5f))
            down(1, Offset(width * 0.5f, height * 0.5f))
        }
        onNodeWithTag("player.playPause").assertDoesNotExist()
        touch { up(0) }
        onNodeWithTag("player.playPause").assertDoesNotExist()
        touch { up(1) }
        onNodeWithTag("player.playPause").assertExists()
        // Two fingers that move are no level swipe, which shows before they are lifted.
        ui = ui.copy(controlsVisible = false)
        waitForIdle()
        touch {
            down(0, Offset(width * 0.25f, height * 0.5f))
            down(1, Offset(width * 0.5f, height * 0.5f))
            repeat(5) {
                updatePointerBy(0, Offset(0f, -20f))
                updatePointerBy(1, Offset(0f, 20f))
                move()
            }
        }
        onNodeWithTag("player.playPause").assertExists()
        assertEquals(0, brightness.sets)
        touch {
            up(0)
            up(1)
        }
    }

    @Test
    fun aFingerLeftOnThePictureAfterASwipeDoesNotShowHiddenControls() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false)
        show()
        touch {
            down(0, Offset(width * 0.25f, height * 0.5f))
            repeat(10) { moveBy(0, Offset(0f, -10f)) }
            down(1, Offset(width * 0.75f, height * 0.5f))
            repeat(5) { moveBy(0, Offset(0f, -10f)) }
            up(0)
        }
        assertEquals(listOf(true, false), swiping)
        touch { repeat(5) { moveBy(1, Offset(3f, 3f)) } }
        assertEquals(0, activity)
        touch { up(1) }
        assertEquals(0, activity)
        // The next touch counts again.
        touch { click(Offset(width * 0.25f, height * 0.5f)) }
        onNodeWithTag("player.playPause").assertExists()
    }

    @Test
    fun aThumbRestingAtTheEdgeDoesNotShowHiddenControlsWhenAnotherFingerSwipes() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false)
        show()
        touch {
            down(0, Offset(5f, height * 0.5f))
            down(1, Offset(width * 0.75f, height * 0.5f))
        }
        assertEquals(0, activity)
        touch {
            repeat(10) { moveBy(1, Offset(0f, -20f)) }
            up(1)
            up(0)
        }
        assertTrue(volume.step > 5)
        assertEquals(0, activity)
        onNodeWithTag("player.playPause").assertDoesNotExist()
    }

    @Test
    fun aSwipeByAnotherFingerLeavesADragOnTheSeekBarItsControls() = runComposeUiTest {
        show()
        val bar = onNodeWithTag("player.seek").getBoundsInRoot()
        val y = with(density) { ((bar.top + bar.bottom) / 2).toPx() }
        touch {
            down(0, Offset(width * 0.3f, y))
            repeat(5) { moveBy(0, Offset(20f, 0f)) }
        }
        touch {
            down(1, Offset(width * 0.25f, height * 0.4f))
            repeat(10) { moveBy(1, Offset(0f, -10f)) }
        }
        assertTrue(brightness.sets > 0)
        onNodeWithTag("player.seek").assertExists()
        touch {
            up(1)
            repeat(5) { moveBy(0, Offset(20f, 0f)) }
            up(0)
        }
        assertEquals(1, seeks.size)
    }

    @Test
    fun theMouseStillShowsHiddenControlsAtOnce() = runComposeUiTest {
        ui = ui.copy(controlsVisible = false)
        show()
        onNodeWithTag("screen.player").performMouseInput {
            moveTo(Offset(width * 0.25f, height * 0.5f))
            press()
        }
        onNodeWithTag("player.playPause").assertExists()
        onNodeWithTag("screen.player").performMouseInput { release() }
    }

    @Test
    fun aSwipeBrokenOffByAnErrorEndsForTheControlsToo() = runComposeUiTest {
        show()
        touch { dragUp(x = 0.25f, by = 0.2f) }
        ui = ui.copy(error = "It broke")
        waitForIdle()
        assertEquals(listOf(true, false), swiping)
        onNodeWithTag("player.close").assertExists()
        touch { up() }
    }

    @Test
    fun aDragCountsWholePercentsAndStaysInRange() {
        val drag = LevelDrag(start = 0.5f, range = 1_000f)
        assertFalse(drag.move(-4f))
        assertTrue(drag.move(-4f), "small moves add up")
        assertEquals(51, drag.percent)
        assertTrue(drag.move(5_000f))
        assertEquals(0, drag.percent)
        assertFalse(drag.move(100f))
        assertTrue(drag.move(-10f))
        assertEquals(1, drag.percent)
        assertFalse(LevelDrag(start = 0.5f, range = 0f).move(-10f))
    }
}

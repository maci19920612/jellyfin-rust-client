package dev.jellyfinrust.client.ui.components

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.testing.PulledPastTheEnd
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PullRefreshUiTest {
    private var refreshing by mutableStateOf(false)
    private var refreshes = 0
    private val list = LazyListState()

    /** Desktop has no overscroll effect of its own, so this stands in for the one of Android or iOS. */
    private val platform = PulledPastTheEnd()

    private fun ComposeUiTest.show(rows: Int = 50, overscroll: Boolean = true, onRefresh: () -> Unit = { refreshing = true }) = setContent {
        CompositionLocalProvider(LocalOverscrollFactory provides platform) {
            JellyfinTheme(overscrollEffects = overscroll) {
                Box(Modifier.size(400.dp, 800.dp)) {
                    PullRefresh(refreshing, { refreshes++; onRefresh() }) {
                        LazyColumn(Modifier.fillMaxSize().testTag("list"), list) {
                            items(rows) { Text("Row $it", Modifier.fillMaxWidth().height(60.dp)) }
                        }
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.swipe() = onNodeWithTag("list").performTouchInput { swipeDown(startY = 50f, endY = 600f) }

    /** Nothing is running or half pulled: an indicator out of sight, above the top edge, has no progress. */
    private fun ComposeUiTest.assertNoIndicator() {
        onNodeWithTag("refresh.idle").assertExists()
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
    }

    @Test
    fun aSwipeDownAtTheTopRefreshesUntilTheRefreshIsOver() = runComposeUiTest {
        show()
        swipe()
        waitForIdle()
        assertEquals(1, refreshes)
        onNodeWithTag("refresh.running").assertExists()
        refreshing = false
        waitForIdle()
        assertNoIndicator()
        swipe()
        assertEquals(2, refreshes) // and it can be done again
    }

    @Test
    fun itNeedsNoOverscrollEffect() = runComposeUiTest {
        show(overscroll = false)
        swipe()
        waitForIdle()
        assertEquals(1, refreshes)
    }

    @Test
    fun theOverscrollEffectGetsOnlyWhatTheRefreshLeaves() = runComposeUiTest {
        show()
        swipe()
        waitForIdle()
        assertEquals(1, refreshes)
        assertFalse(platform.pulled, "the list stretches while the indicator is pulled")
        refreshing = false
        runOnIdle { list.requestScrollToItem(49) }
        onNodeWithTag("list").performTouchInput { swipeUp() }
        assertTrue(runOnIdle { platform.pulled }, "no effect at the other end")
        assertEquals(1, refreshes)
    }

    @Test
    fun contentThatDoesNotFillTheScreenRefreshesToo() = runComposeUiTest {
        show(rows = 1)
        swipe()
        waitForIdle()
        assertEquals(1, refreshes)
    }

    @Test
    fun aRefreshThatIsOverAtOnceLeavesNoIndicator() = runComposeUiTest {
        show(onRefresh = {}) // a refused connection: over before it is ever shown as running
        swipe()
        waitForIdle()
        assertEquals(1, refreshes)
        assertNoIndicator()
        swipe()
        assertEquals(2, refreshes)
    }

    @Test
    fun aSwipeFurtherDownTheListOnlyScrolls() = runComposeUiTest {
        show()
        runOnIdle { list.requestScrollToItem(30) }
        swipe()
        waitForIdle()
        assertEquals(0, refreshes)
    }

    @Test
    fun aMouseWheelTurnedAtTheTopDoesNothing() = runComposeUiTest {
        show()
        // Down a little, so that the wheel up has something to scroll and reaches the top with some of its turn left.
        onNodeWithTag("list").performMouseInput { moveTo(center); scroll(1f) }
        waitForIdle()
        repeat(5) { onNodeWithTag("list").performMouseInput { scroll(-20f) } }
        waitForIdle()
        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
        assertEquals(0, refreshes)
        assertNoIndicator() // no half pulled one either: a wheel has no release that would take it away
    }

    @Test
    fun theIndicatorKeepsClearOfTheStatusBar() = runComposeUiTest {
        refreshing = true
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalContentInsets provides androidx.compose.foundation.layout.PaddingValues(top = 40.dp)) {
                    PullRefresh(refreshing, {}) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        assertEquals(40.dp, onNodeWithTag("refresh.running").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun anAccessibilityScrollAtTheTopAfterATouchLeavesNoIndicator() = runComposeUiTest {
        show()
        onNodeWithTag("list").performTouchInput { down(center); up() }
        mainClock.advanceTimeBy(1_000)
        // As Page Up does too: a scroll that no finger makes and no release ends.
        onNodeWithTag("list").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -300f) }
        waitForIdle()
        assertEquals(0, refreshes)
        assertNoIndicator()
    }

    @Test
    fun aFlingStopsAtTheTopSoTheNextTapArrives() = runComposeUiTest {
        show()
        runOnIdle { list.requestScrollToItem(30) }
        waitForIdle()
        mainClock.autoAdvance = false
        onNodeWithTag("list").performTouchInput { swipeDown(startY = 100f, endY = 400f, durationMillis = 60) }
        var frames = 0
        while (list.canScrollBackward && frames++ < 300) mainClock.advanceTimeByFrame()
        assertEquals(false, list.canScrollBackward, "the fling reached the top")
        assertTrue(frames * 16 > 200, "well after the finger was lifted: $frames frames")
        repeat(3) { mainClock.advanceTimeByFrame() }
        assertEquals(false, list.isScrollInProgress) // a list still flinging takes the next tap to stop itself
        assertEquals(0, refreshes)
    }
}

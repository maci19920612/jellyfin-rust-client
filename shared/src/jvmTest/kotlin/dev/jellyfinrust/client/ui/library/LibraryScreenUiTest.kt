package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ItemsResult
import kotlinx.io.IOException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import kotlin.test.assertEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LibraryScreenUiTest {
    @Test
    fun scrollingToEndRequestsMore() = runComposeUiTest {
        var reported = -1
        val state = LibraryState(items = (0 until 50).map { movie("m$it", "Movie $it") })
        setContent {
            JellyfinTheme { LibraryContent("Movies", state, LazyGridState(), { null }, {}, { reported = maxOf(reported, it) }, {}) }
        }
        onNodeWithTag("library.grid").performScrollToIndex(49)
        waitForIdle()
        assertTrue(reported >= 35, "reported $reported")
    }

    @Test
    fun showsEmptyState() = runComposeUiTest {
        setContent { JellyfinTheme { LibraryContent("Movies", LibraryState(endReached = true), LazyGridState(), { null }, {}, {}, {}) } }
        onNodeWithText("This library is empty").assertExists()
    }

    @Test
    fun downloadedItemsAreMarked() = runComposeUiTest {
        val state = LibraryState(items = listOf(movie("m1", "Kept"), movie("m2", "Streamed")), endReached = true)
        setContent { JellyfinTheme { LibraryContent("Movies", state, LazyGridState(), { null }, {}, {}, {}, downloaded = { it.id == "m1" }) } }
        onNode(hasTestTag("poster.downloaded") and hasAnyAncestor(hasTestTag("poster.Kept")), useUnmergedTree = true).assertExists()
        onNode(hasTestTag("poster.downloaded") and hasAnyAncestor(hasTestTag("poster.Streamed")), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aPlayedItemShowsTheWatchedCheckAndAnUnplayedOneDoesNot() = runComposeUiTest {
        val seen = movie("m1", "Seen").copy(userData = UserItemDataDto(played = true))
        val state = LibraryState(items = listOf(seen, movie("m2", "Unseen")), endReached = true)
        setContent { JellyfinTheme { LibraryContent("Movies", state, LazyGridState(), { null }, {}, {}, {}) } }
        onNode(hasTestTag("poster.played") and hasAnyAncestor(hasTestTag("poster.Seen")), useUnmergedTree = true).assertExists()
        onNode(hasTestTag("poster.played") and hasAnyAncestor(hasTestTag("poster.Unseen")), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun showsTitle() = runComposeUiTest {
        setContent { JellyfinTheme { LibraryContent("Movies", LibraryState(items = listOf(movie("m1")), endReached = true), LazyGridState(), { null }, {}, {}, {}) } }
        onNodeWithText("Movies").assertExists()
    }

    @Test
    fun aPageThatKeepsTheLastVisibleIndexStillChecksForMore() = runComposeUiTest {
        val calls = mutableListOf<Int>()
        var state by mutableStateOf(LibraryState(items = (0 until 5).map { movie("m$it") }, loadingMore = true))
        val grid = LazyGridState()
        setContent { JellyfinTheme { LibraryContent("Movies", state, grid, { null }, {}, { calls += it }, {}) } }
        waitForIdle()
        val before = calls.size
        // One more item lands where the spinner was: the last visible index doesn't change.
        state = LibraryState(items = (0 until 6).map { movie("m$it") })
        waitForIdle()
        assertTrue(calls.size > before, "calls $calls")
    }

    @Test
    fun anItemThatCannotBeOpenedIsGreyedAndTapsDoNothing() = runComposeUiTest {
        val opened = mutableListOf<String>()
        val state = LibraryState(items = listOf(movie("m1", "Here"), movie("m2", "Not here")), endReached = true)
        setContent {
            JellyfinTheme {
                LibraryContent("Movies", state, LazyGridState(), { null }, { opened += it.id }, {}, {}, available = { it.id == "m1" })
            }
        }
        onNodeWithTag("poster.Not here").assertIsNotEnabled().performClick()
        onNodeWithTag("poster.Here").assertIsEnabled().performClick()
        assertEquals(listOf("m1"), opened)
    }

    private var items = (0 until 50).map { movie("m$it", "Movie $it") }
    private var up = true
    private var requests = 0
    /** How often a refresh asked whether the server is there. */
    private var checks = 0

    private fun ComposeUiTest.showScreen(): LibraryModel {
        val model = LibraryModel(
            { _, _, start, limit -> requests++; if (up) ItemsResult(items.drop(start).take(limit), items.size, start) else throw ApiException.Network(IOException("x")) },
            "l1", "movies", checkServer = { checks++; up },
        )
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 800.dp)) { LibraryScreen("Movies", model, { null }, {}) } } }
        return model
    }

    private fun ComposeUiTest.waitFor(matcher: SemanticsMatcher) = waitUntil { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private fun ComposeUiTest.swipeDownOn(matcher: SemanticsMatcher) = onNode(matcher).performTouchInput { swipeDown(startY = 10f, endY = 600f) }

    @Test
    fun aSwipeDownBringsWhatIsNewIntoView() = runComposeUiTest {
        showScreen()
        waitFor(hasTestTag("poster.Movie 0"))
        items = listOf(movie("new", "Newest")) + items.drop(1)
        swipeDownOn(hasTestTag("library.grid"))
        waitFor(hasTestTag("poster.Newest"))
        waitFor(hasTestTag("refresh.idle"))
        onNodeWithTag("poster.Newest").assertIsDisplayed()
        onNodeWithTag("poster.Movie 0").assertDoesNotExist()
    }

    @Test
    fun aSwipeDownOnTheTitleRefreshesToo() = runComposeUiTest {
        showScreen()
        waitFor(hasTestTag("poster.Movie 0"))
        items = listOf(movie("new", "Newest")) + items
        swipeDownOn(hasText("Movies"))
        waitFor(hasTestTag("poster.Newest"))
    }

    @Test
    fun theTitleMovesTheGridButIsNoListOfItsOwnForScreenReaders() = runComposeUiTest {
        val model = showScreen()
        waitFor(hasTestTag("poster.Movie 0"))
        onAllNodes(hasScrollAction(), useUnmergedTree = true).assertCountEquals(1)
        onNodeWithText("Movies").assertExists()
        onNodeWithText("Movies").performMouseInput { moveTo(center); scroll(3f) }
        waitForIdle()
        assertTrue(model.gridState.canScrollBackward, "the wheel over the title does nothing")
    }

    @Test
    fun aSwipeFurtherDownTheGridOnlyScrolls() = runComposeUiTest {
        val model = showScreen()
        waitFor(hasTestTag("poster.Movie 0"))
        for (from in listOf(hasTestTag("library.grid"), hasText("Movies"))) {
            onNodeWithTag("library.grid").performScrollToIndex(40)
            val before = requests
            onNode(from).performTouchInput { swipeDown(startY = 10f, endY = 300f, durationMillis = 1_000) }
            waitForIdle()
            assertTrue(model.gridState.firstVisibleItemIndex in 1 until 40, "at ${model.gridState.firstVisibleItemIndex}")
            assertEquals(before, requests)
        }
    }

    @Test
    fun anEmptyLibraryCanBeSwipedDown() = runComposeUiTest {
        items = emptyList()
        showScreen()
        waitFor(hasText("This library is empty"))
        items = listOf(movie("m1", "First"))
        swipeDownOn(hasScrollAction())
        waitFor(hasTestTag("poster.First"))
    }

    @Test
    fun aFailedLibraryCanBeSwipedDown() = runComposeUiTest {
        up = false
        showScreen()
        waitFor(hasText("Retry"))
        swipeDownOn(hasScrollAction())
        waitUntil { checks == 1 }
        waitFor(hasTestTag("refresh.idle"))
        onNodeWithText("Can't reach the server").assertExists() // still
        up = true
        swipeDownOn(hasScrollAction())
        waitFor(hasTestTag("poster.Movie 0"))
    }

    @Test
    fun aFailedRefreshLeavesTheGridAlone() = runComposeUiTest {
        showScreen()
        waitFor(hasTestTag("poster.Movie 0"))
        up = false
        swipeDownOn(hasTestTag("library.grid"))
        waitUntil { checks == 1 }
        waitFor(hasTestTag("refresh.idle"))
        onNodeWithTag("poster.Movie 0").assertIsDisplayed()
        onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test
    fun somethingNewAtTheStartIsInViewOnlyWhenTheGridIsThere() = runComposeUiTest {
        fun movies(ids: IntRange) = LibraryState(ids.map { movie("m$it", "Movie $it") }, endReached = true)
        var state by mutableStateOf(movies(20..69))
        val grid = LazyGridState()
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 800.dp)) { LibraryContent("Movies", state, grid, { null }, {}, {}, {}) } } }
        val first = onNodeWithTag("poster.Movie 20").fetchSemanticsNode().positionInRoot
        state = movies(10..69) // more than fits a row
        waitForIdle()
        assertEquals(first, onNodeWithTag("poster.Movie 10").fetchSemanticsNode().positionInRoot)
        onNodeWithTag("library.grid").performScrollToIndex(30)
        waitForIdle()
        val shown = state.items[grid.firstVisibleItemIndex].id
        state = movies(0..69)
        waitForIdle()
        assertEquals(shown, state.items[grid.firstVisibleItemIndex].id)
    }
}

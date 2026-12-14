package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.lazy.grid.LazyGridState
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
}

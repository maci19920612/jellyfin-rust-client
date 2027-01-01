package dev.jellyfinrust.client.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ItemsResult
import kotlinx.coroutines.flow.MutableStateFlow
import dev.jellyfinrust.client.api.BaseItemDto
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
import dev.jellyfinrust.client.data.PageSource
import dev.jellyfinrust.client.data.SavedPageSource
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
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

    /** What is available offline; empty is online. */
    private val offline = MutableStateFlow(emptyList<BaseItemDto>())

    private fun ComposeUiTest.showScreen(): LibraryModel {
        val model = LibraryModel(
            { _, _, start, limit -> requests++; if (up) ItemsResult(items.drop(start).take(limit), items.size, start) else throw ApiException.Network(IOException("x")) },
            "l1", "movies", checkServer = { checks++; up }, available = offline,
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

    private val movies = (0 until 60).map { movie("m$it", "Movie $it") }

    /** A phone-sized grid (two columns) of [state], counting what is reported as near the end. */
    private fun ComposeUiTest.showGrid(grid: LazyGridState, reported: MutableList<Int> = mutableListOf(), state: () -> LibraryState) = setContent {
        JellyfinTheme {
            Box(Modifier.size(400.dp, 800.dp)) {
                val shown = state()
                LibraryContent(
                    "Movies", shown, grid, { null }, {}, { reported += it }, {},
                    available = { item -> shown.available.isEmpty() || shown.available.any { it.id == item.id } },
                )
            }
        }
    }

    private fun ComposeUiTest.top(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    @Test
    fun offlineTheAvailableOnesComeFirstUnderTheirOwnHeading() = runComposeUiTest {
        val state = LibraryState(movies.take(4), endReached = true, available = listOf(movies[2], movies[50]))
        showGrid(LazyGridState()) { state }
        onNodeWithTag("library.available").assertTextEquals("Available offline").assert(isHeading())
        onNodeWithTag("library.unavailable").assertTextEquals("Not downloaded").assert(isHeading())
        assertTrue(top("library.available") < top("poster.Movie 2"))
        assertEquals(top("poster.Movie 2"), top("poster.Movie 50"))
        assertTrue(top("poster.Movie 50") < top("library.unavailable"))
        assertTrue(top("library.unavailable") < top("poster.Movie 0"))
        onAllNodesWithTag("poster.Movie 2").assertCountEquals(1)
        onNodeWithTag("poster.Movie 2").assertIsEnabled()
        onNodeWithTag("poster.Movie 0").assertIsNotEnabled()
    }

    @Test
    fun withNothingAvailableThereAreNoHeadings() = runComposeUiTest {
        showGrid(LazyGridState()) { LibraryState(movies.take(4), endReached = true) }
        onNodeWithTag("library.available").assertDoesNotExist()
        onNodeWithTag("library.unavailable").assertDoesNotExist()
        assertEquals(top("poster.Movie 0"), top("poster.Movie 1"))
    }

    @Test
    fun whatIsAvailableShowsEvenIfThePagesDoNot() = runComposeUiTest {
        showGrid(LazyGridState()) { LibraryState(error = "Can't reach the server", available = listOf(movies[2])) }
        onNodeWithTag("poster.Movie 2").assertIsDisplayed()
        onNodeWithTag("library.unavailable").assertDoesNotExist()
        onNodeWithText("Retry").assertExists()
    }

    @Test
    fun atTheTopGoingOfflineShowsTheGroupAndGoingOnlineTheFirstMovies() = runComposeUiTest {
        var state by mutableStateOf(LibraryState(movies))
        showGrid(LazyGridState()) { state }
        waitForIdle()
        state = state.copy(available = listOf(movies[40]))
        waitForIdle()
        onNodeWithTag("library.available").assertIsDisplayed()
        onNodeWithTag("poster.Movie 40").assertIsDisplayed()
        state = state.copy(available = emptyList())
        waitForIdle()
        onNodeWithTag("poster.Movie 0").assertIsDisplayed()
        onNodeWithTag("poster.Movie 40").assertDoesNotExist()
    }

    @Test
    fun scrolledDownTheViewStaysInPlaceWhenTheAppGoesOfflineAndBack() = runComposeUiTest {
        var state by mutableStateOf(LibraryState(movies))
        val grid = LazyGridState()
        showGrid(grid) { state }
        runOnIdle { grid.requestScrollToItem(30, 25) }
        waitForIdle()
        val before = top("poster.Movie 31")
        // The first poster in view is one that moves up into the group.
        state = state.copy(available = listOf(movies[2], movies[4], movies[30]))
        waitForIdle()
        onNodeWithTag("poster.Movie 31").assertIsDisplayed()
        assertEquals(before, top("poster.Movie 31"))
        onNodeWithTag("library.available").assertDoesNotExist() // scrolled away, above
        state = state.copy(available = emptyList())
        waitForIdle()
        assertEquals(before, top("poster.Movie 31"))
        onNodeWithTag("poster.Movie 30").assertIsDisplayed()
    }

    @Test
    fun aSwitchWhileAnotherScreenIsShownKeepsThePlaceToo() = runComposeUiTest {
        var state by mutableStateOf(LibraryState(movies))
        var here by mutableStateOf(true)
        val grid = LazyGridState()
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 800.dp)) { if (here) LibraryContent("Movies", state, grid, { null }, {}, {}, {}) } } }
        runOnIdle { grid.requestScrollToItem(30) }
        waitForIdle()
        val before = top("poster.Movie 31")
        here = false
        waitForIdle()
        state = state.copy(available = listOf(movies[30]))
        here = true
        waitForIdle()
        assertEquals(before, top("poster.Movie 31"))
    }

    @Test
    fun withGroupsTheEndIsStillCountedInLoadedItems() = runComposeUiTest {
        // 30 loaded, 20 more available ones of later pages, two headings: 52 cells.
        val reported = mutableListOf<Int>()
        val grid = LazyGridState()
        showGrid(grid, reported) { LibraryState(movies.take(30), available = movies.drop(40)) }
        waitForIdle()
        assertTrue(reported.max() < 15, "the top is not near the end: $reported")
        onNodeWithTag("library.grid").performScrollToIndex(51)
        waitForIdle()
        assertEquals(29, reported.max())
    }

    @Test
    fun aPageOfOnlyAvailableItemsDoesNotStopThePaging() = runComposeUiTest {
        // The second page adds no cell: all of it is in the group already.
        val all = (0 until 200).map { movie("m$it", "Movie $it") }
        val starts = mutableListOf<Int>()
        val source = PageSource { _, _, start, limit -> starts += start; ItemsResult(all.drop(start).take(limit), all.size, start) }
        val model = LibraryModel(source, "l1", "movies", Dispatchers.Unconfined, available = flowOf(all.take(120)))
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 800.dp)) { LibraryScreen("Movies", model, { null }, {}) } } }
        repeat(8) {
            onNodeWithTag("library.grid").performScrollToIndex(model.state.value.groups().size - 1)
            waitForIdle()
        }
        assertEquals(listOf(0, 50, 100, 150), starts)
        onNodeWithTag("poster.Movie 199").assertIsDisplayed()
    }

    @Test
    fun aFailedSwipeLeavesTheGroupsAndOneThatFindsTheServerShowsWhatIsNewFirst() = runComposeUiTest {
        offline.value = listOf(items[40], movie("m90", "Movie 90"))
        showScreen()
        waitFor(hasTestTag("library.available"))
        waitFor(hasTestTag("poster.Movie 0"))
        up = false
        for ((i, from) in listOf(hasTestTag("library.available"), hasText("Movies"), hasTestTag("library.unavailable")).withIndex()) {
            onNode(from).performTouchInput { swipeDown(startY = 5f, endY = 500f) }
            waitUntil { checks == i + 1 }
            waitFor(hasTestTag("refresh.idle"))
            onNodeWithTag("library.available").assertIsDisplayed()
            onNodeWithTag("poster.Movie 90").assertIsDisplayed()
            onNodeWithTag("poster.Movie 0").assertIsDisplayed()
            onNodeWithText("Retry").assertDoesNotExist()
        }
        // The server is back with something new; its page lands while the groups still show.
        up = true
        items = listOf(movie("new", "Newest")) + items
        onNodeWithTag("library.available").performTouchInput { swipeDown(startY = 5f, endY = 500f) }
        waitFor(hasTestTag("poster.Newest"))
        onNodeWithTag("library.available").assertIsDisplayed()
        offline.value = emptyList()
        waitUntil { onAllNodesWithTag("library.available").fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("poster.Newest").assertIsDisplayed()
        onNodeWithTag("poster.Movie 90").assertDoesNotExist()
        waitFor(hasTestTag("refresh.idle"))
    }

    @Test
    fun theGroupsGoingBeforeTheRefreshedPageLandsShowsWhatIsNewToo() = runComposeUiTest {
        var state by mutableStateOf(LibraryState(movies, available = listOf(movies[40])))
        showGrid(LazyGridState()) { state }
        waitForIdle()
        state = state.copy(available = emptyList())
        waitForIdle()
        state = LibraryState(listOf(movie("new", "Newest")) + movies)
        waitForIdle()
        onNodeWithTag("poster.Newest").assertIsDisplayed()
        // And both at once.
        state = LibraryState(movies, available = listOf(movies[40]))
        waitForIdle()
        state = LibraryState(listOf(movie("new", "Newest")) + movies)
        waitForIdle()
        onNodeWithTag("poster.Newest").assertIsDisplayed()
    }

    @Test
    fun pagingGoesOnFromARefreshedListWithGroups() = runComposeUiTest {
        items = (0 until 120).map { movie("m$it", "Movie $it") }
        offline.value = items.drop(100)
        val model = showScreen()
        waitFor(hasTestTag("library.available"))
        repeat(4) {
            onNodeWithTag("library.grid").performScrollToIndex(model.state.value.groups().size - 1)
            waitForIdle()
        }
        assertEquals(120, model.state.value.items.size)
        onNodeWithTag("library.grid").performScrollToIndex(0)
        requests = 0
        swipeDownOn(hasTestTag("library.grid"))
        waitUntil { model.state.value.items.size == 50 }
        waitFor(hasTestTag("refresh.idle"))
        assertEquals(1, requests, "the top is not near the end")
        repeat(4) {
            onNodeWithTag("library.grid").performScrollToIndex(model.state.value.groups().size - 1)
            waitForIdle()
        }
        assertEquals(3, requests)
        assertEquals(items, model.state.value.items)
        assertTrue(model.state.value.endReached)
    }

    @Test
    fun aDownloadDeletedOrFinishedWhileTheListIsOpenMovesItsPosterOnly() = runComposeUiTest {
        var state by mutableStateOf(LibraryState(movies, available = listOf(movies[2], movies[4])))
        val grid = LazyGridState()
        showGrid(grid) { state }
        runOnIdle { grid.requestScrollToItem(30, 25) }
        waitForIdle()
        for (available in listOf(listOf(movies[4]), listOf(movies[4], movies[6], movies[50]), emptyList())) {
            // The first poster in view; those after it can move by a row, as the columns shift.
            val first = grid.layoutInfo.visibleItemsInfo.first()
            state = state.copy(available = available)
            waitForIdle()
            assertEquals(first.offset.y, grid.layoutInfo.visibleItemsInfo.single { it.key == first.key }.offset.y, "with ${available.map { it.id }}")
        }
        onNodeWithTag("library.grid").performScrollToIndex(0)
        state = state.copy(available = listOf(movies[4]))
        waitForIdle()
        onNodeWithTag("library.available").assertIsDisplayed()
        state = state.copy(available = emptyList()) // the last one deleted
        waitForIdle()
        onNodeWithTag("library.unavailable").assertDoesNotExist()
        onNodeWithTag("poster.Movie 0").assertIsDisplayed()
    }

    @Test
    fun scrollPositionIsPreservedWhenSavedPagesAreReplacedByFreshPages() = runComposeUiTest {
        val all = (0 until 120).map { movie("m$it", "Movie $it") }
        val updated = listOf(movie("new1", "New 1"), movie("new2", "New 2")) + all
        val gate0 = CompletableDeferred<Unit>()
        val gate50 = CompletableDeferred<Unit>()
        val model = LibraryModel(
            source = { _, _, start, limit ->
                when (start) {
                    0 -> gate0.await()
                    50 -> gate50.await()
                }
                ItemsResult(updated.drop(start).take(limit), updated.size, start)
            },
            libraryId = "l1",
            collectionType = "movies",
            saved = SavedPageSource { _, _, start, limit -> ItemsResult(all.drop(start).take(limit), all.size, start) },
        )
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 800.dp)) { LibraryScreen("Movies", model, { null }, {}) } } }
        waitFor(hasTestTag("poster.Movie 0"))
        // Scroll to the end of page 0 to trigger loading saved page 50, then pin Movie 60 partially scrolled down.
        onNodeWithTag("library.grid").performScrollToIndex(49)
        waitUntil { model.state.value.items.size >= 100 }
        onNodeWithTag("library.grid").performScrollToIndex(60)
        runOnIdle { model.gridState.requestScrollToItem(60, 25) }
        waitForIdle()
        waitFor(hasTestTag("poster.Movie 60"))
        val before = top("poster.Movie 60")

        // Page 0 refreshes with 2 new items prepended; Movie 60 stays in place.
        gate0.complete(Unit)
        waitUntil { model.state.value.items.firstOrNull()?.id == "new1" }
        waitForIdle()
        assertEquals(before, top("poster.Movie 60"))

        // Page 50 refreshes shifting Movie 60 forward by 2 indices; Movie 60 still stays in place.
        gate50.complete(Unit)
        waitUntil { model.state.value.items.any { it.id == "m48" } }
        waitForIdle()
        assertEquals(before, top("poster.Movie 60"))
    }

    @Test
    fun aPosterPushedToTheNextPageStaysInPlaceWhileThatPageIsOnItsWay() = runComposeUiTest {
        val all = (0 until 120).map { movie("m$it", "Movie $it") }
        val updated = listOf(movie("new1", "New 1"), movie("new2", "New 2")) + all
        val gates = mapOf(0 to CompletableDeferred<Unit>(), 50 to CompletableDeferred())
        val model = LibraryModel(
            source = { _, _, start, limit -> gates[start]?.await(); ItemsResult(updated.drop(start).take(limit), updated.size, start) },
            libraryId = "l1",
            collectionType = "movies",
            saved = SavedPageSource { _, _, start, limit -> ItemsResult(all.drop(start).take(limit), all.size, start) },
        )
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 800.dp)) { LibraryScreen("Movies", model, { null }, {}) } } }
        waitFor(hasTestTag("poster.Movie 0"))
        onNodeWithTag("library.grid").performScrollToIndex(49)
        waitUntil { model.state.value.items.size >= 100 }
        runOnIdle { model.gridState.requestScrollToItem(48, 25) } // the last row of the first page
        waitForIdle()
        val before = top("poster.Movie 48")
        for ((start, gate) in gates) {
            gate.complete(Unit)
            waitUntil { if (start == 0) model.state.value.items.first().id == "new1" else model.state.value.items.getOrNull(101)?.id == "m99" }
            waitForIdle()
            assertEquals(before, top("poster.Movie 48"), "after the page at $start")
        }
    }
}

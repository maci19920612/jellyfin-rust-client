package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.api.ApiException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import dev.jellyfinrust.client.data.HomeSource
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.LatestRow
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.library
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import dev.jellyfinrust.client.playback.RemotePlayback
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class HomeScreenUiTest {
    private val data = HomeData(
        resume = listOf(episode("e1", name = "Pilot")),
        latest = listOf(LatestRow(library("l1", "Movies", "movies"), listOf(movie("m1", "Test Movie")))),
        libraries = listOf(library("l1", "Movies", "movies")),
        nextUp = listOf(episode("e2", name = "Second")),
    )

    @Test
    fun showsSections() = runComposeUiTest {
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, {}, {}) } }
        // The web home's sections, in its order.
        val titles = listOf("My Media", "Continue Watching", "Next Up", "Recently Added in Movies")
        val tops = titles.map { onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        onNodeWithTag("poster.Test Movie").assertExists()
        onNodeWithTag("poster.Second").assertExists()
    }

    @Test
    fun continueWatchingCardsAreWideAndPostersTall() = runComposeUiTest {
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, {}, {}) } }
        val wide = onNodeWithTag("poster.Pilot", useUnmergedTree = true).fetchSemanticsNode().children.first().size
        val tall = onNodeWithTag("poster.Test Movie", useUnmergedTree = true).fetchSemanticsNode().children.first().size
        assertTrue(wide.width > wide.height, "Continue Watching is 16:9")
        assertTrue(tall.height > tall.width, "Recently Added is 2:3")
    }

    private fun androidx.compose.ui.test.ComposeUiTest.playedBadgeIn(title: String) = onAllNodes(hasTestTag("poster.played") and hasAnyAncestor(hasTestTag("poster.$title")), useUnmergedTree = true)

    @Test
    fun aPlayedItemShowsTheWatchedCheckAndAnUnplayedOneDoesNot() = runComposeUiTest {
        val played = UserItemDataDto(played = true)
        val watched = data.copy(
            resume = listOf(episode("e1", name = "Pilot", played = true)),
            latest = listOf(LatestRow(library("l1", "Movies", "movies"), listOf(movie("m1", "Test Movie").copy(userData = played), movie("m2", "Other Movie")))),
        )
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(watched), { null }, {}, {}) } }
        playedBadgeIn("Pilot").assertCountEquals(1) // a landscape card
        playedBadgeIn("Second").assertCountEquals(0)
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(3)
        playedBadgeIn("Test Movie").assertCountEquals(1) // a poster
        playedBadgeIn("Other Movie").assertCountEquals(0)
    }

    @Test
    fun aLibraryTileOpensTheLibrary() = runComposeUiTest {
        var opened: String? = null
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, {}, {}, onOpenLibrary = { opened = it.id }) } }
        onNodeWithTag("home.library.Movies").performClick()
        assertEquals("l1", opened)
    }

    @Test
    fun aLibraryTileIsCoveredByItsNewestItem() = runComposeUiTest {
        // rust-impl never lists a library's own image: the web covers the tile with the newest item's poster.
        val covers = mutableMapOf<String, String?>()
        val twoLibraries = data.copy(
            libraries = listOf(library("l1", "Movies", "movies"), library("l2", "Shows", "tvshows")),
            latest = listOf(LatestRow(library("l1", "Movies", "movies"), listOf(movie("m1"), movie("m9")))),
        )
        setContent {
            JellyfinTheme {
                HomeContent(Loadable.Ready(twoLibraries), { null }, {}, {}, libraryModel = { library, cover -> covers[library.id] = cover?.id; null })
            }
        }
        waitForIdle()
        assertEquals(mapOf<String, String?>("l1" to "m1", "l2" to null), covers)
    }

    @Test
    fun clickOpensItem() = runComposeUiTest {
        var opened: String? = null
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, { opened = it.id }, {}) } }
        // The fourth section, below the fold: scroll the page (the first scrollable) to it.
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(3)
        onNodeWithTag("poster.Test Movie").performClick()
        assertEquals("m1", opened)
    }

    @Test
    fun downloadedItemsAreMarked() = runComposeUiTest {
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, {}, {}, downloaded = { it.id == "m1" }) } }
        onNode(hasTestTag("poster.downloaded") and hasAnyAncestor(hasTestTag("poster.Test Movie")), useUnmergedTree = true).assertExists()
        onNode(hasTestTag("poster.downloaded") and hasAnyAncestor(hasTestTag("poster.Pilot")), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun errorShowsRetry() = runComposeUiTest {
        var retried = 0
        setContent { JellyfinTheme { HomeContent(Loadable.Failed("Can't reach the server"), { null }, {}, { retried++ }) } }
        onNodeWithText("Can't reach the server").assertExists()
        onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun emptyLibraryShowsMessage() = runComposeUiTest {
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(HomeData(emptyList(), emptyList())), { null }, {}, {}) } }
        onNodeWithText("Nothing here yet. Add media to a library on the server.").assertExists()
    }

    @Test
    fun cardsThatCannotBeOpenedAreGreyedAndTapsDoNothing() = runComposeUiTest {
        val opened = mutableListOf<String>()
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, { opened += it.id }, {}, available = { it.id == "m1" }) } }
        onNodeWithTag("poster.Pilot").assertIsNotEnabled().performClick()
        onNodeWithTag("poster.Second").assertIsNotEnabled()
        onNodeWithTag("home.library.Movies").assertIsEnabled() // libraries stay open to browse
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(3)
        onNodeWithTag("poster.Test Movie").assertIsEnabled().performClick()
        assertEquals(listOf("m1"), opened)
    }

    private val manyRows = data.copy(latest = (1..12).map { n -> LatestRow(library("l$n", "Library $n", "movies"), (1..12).map { movie("m$n-$it", "Movie $n-$it") }) })

    @Test
    fun aSwipeDownRefreshesInPlace() = runComposeUiTest {
        var answer = CompletableDeferred(data)
        val model = HomeModel(HomeSource { answer.await() })
        setContent { JellyfinTheme { HomeScreen(model, { null }, {}) } }
        waitUntil { onAllNodes(hasTestTag("home.list")).fetchSemanticsNodes().isNotEmpty() }
        answer = CompletableDeferred()
        onNodeWithTag("home.list").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }
        waitUntil { onAllNodes(hasTestTag("refresh.running")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("poster.Pilot").assertExists() // the rows stay
        onNodeWithTag("loading").assertDoesNotExist()
        answer.complete(data.copy(resume = listOf(episode("e9", name = "Finale"))))
        waitUntil { onAllNodes(hasTestTag("poster.Finale")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { onAllNodes(hasTestTag("refresh.idle")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun anEmptyHomeCanBeSwipedDownToo() = runComposeUiTest {
        var fetches = 0
        val model = HomeModel(HomeSource { fetches++; HomeData(emptyList(), emptyList()) })
        setContent { JellyfinTheme { HomeScreen(model, { null }, {}) } }
        waitUntil { onAllNodes(hasText("Nothing here yet", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val before = fetches
        onNodeWithTag("screen.home").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }
        waitUntil { fetches > before }
    }

    @Test
    fun newDataKeepsTheScrollPosition() = runComposeUiTest {
        var state by mutableStateOf<Loadable<HomeData>>(Loadable.Ready(manyRows))
        setContent { JellyfinTheme { HomeContent(state, { null }, {}, {}) } }
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(8)
        val before = onNodeWithText("Recently Added in Library 6").fetchSemanticsNode().boundsInRoot
        state = Loadable.Ready(manyRows.copy(resume = listOf(episode("e7", name = "Newer")) + manyRows.resume))
        waitForIdle()
        assertEquals(before, onNodeWithText("Recently Added in Library 6").fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun somethingNewAtTheFrontOfARowIsInView() = runComposeUiTest {
        fun home(ids: IntRange) = Loadable.Ready(data.copy(resume = ids.map { episode("e$it", name = "Part $it") }))
        var state by mutableStateOf<Loadable<HomeData>>(home(5..12))
        setContent { JellyfinTheme { HomeContent(state, { null }, {}, {}) } }
        val first = onNodeWithTag("poster.Part 5").fetchSemanticsNode().positionInRoot
        state = home(4..12)
        waitForIdle()
        assertEquals(first, onNodeWithTag("poster.Part 4").fetchSemanticsNode().positionInRoot)
        // A row that was scrolled stays where it is.
        onNode(hasScrollToNodeAction() and hasAnyDescendant(hasTestTag("poster.Part 4")) and !hasTestTag("home.list")).performScrollToIndex(5)
        val before = onNodeWithTag("poster.Part 9").fetchSemanticsNode().boundsInRoot
        state = home(3..12)
        waitForIdle()
        assertEquals(before, onNodeWithTag("poster.Part 9").fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun aFailedHomeCanBeSwipedDownToo() = runComposeUiTest {
        var up = false
        val model = HomeModel(HomeSource { if (up) data else throw ApiException.Network(java.io.IOException("x")) })
        setContent { JellyfinTheme { HomeScreen(model, { null }, {}) } }
        waitUntil { onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty() }
        up = true
        onNodeWithTag("screen.home").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }
        waitUntil { onAllNodes(hasTestTag("home.list")).fetchSemanticsNodes().isNotEmpty() }
    }

    private val elsewhere = RemotePlayback("s1", "tv", "Living Room TV", episode("e7", seriesId = "s9", name = "Elsewhere"), 10_000, false, null, null, null, null)

    @Test
    fun aPlaybackOnAnotherDeviceIsOfferedOnTop() = runComposeUiTest {
        var continued: String? = null
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, {}, {}, elsewhere = listOf(elsewhere), onContinueHere = { continued = it.sessionId }) } }
        onNodeWithText("Playing on Living Room TV").assertExists()
        onNodeWithText("Series s9").assertExists()
        onNodeWithText("S1E1 - Elsewhere").assertExists()
        assertTrue(onNodeWithTag("home.elsewhere").fetchSemanticsNode().boundsInRoot.bottom < onNodeWithText("My Media").fetchSemanticsNode().boundsInRoot.top)
        onNodeWithText("Continue here").performClick()
        assertEquals("s1", continued)
    }

    @Test
    fun aPausedPlaybackSaysSo() = runComposeUiTest {
        setContent { JellyfinTheme { HomeContent(Loadable.Ready(data), { null }, {}, {}, elsewhere = listOf(elsewhere.copy(paused = true))) } }
        onNodeWithText("Paused on Living Room TV").assertExists()
    }

    @Test
    fun anOfferThatComesLaterIsSeenAtTheTopAndDoesNotMoveAScrolledList() = runComposeUiTest {
        var offers by mutableStateOf(emptyList<RemotePlayback>())
        setContent { JellyfinTheme { Box(Modifier.size(400.dp, 500.dp)) { HomeContent(Loadable.Ready(data), { null }, {}, {}, elsewhere = offers) } } }
        onNodeWithTag("home.elsewhere").assertDoesNotExist()
        offers = listOf(elsewhere)
        onNodeWithTag("home.elsewhere").assertIsDisplayed()
        offers = emptyList()
        onNodeWithText("My Media").assertIsDisplayed()

        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(2)
        val before = onNodeWithText("Next Up").fetchSemanticsNode().boundsInRoot.top
        offers = listOf(elsewhere)
        assertEquals(before, onNodeWithText("Next Up").fetchSemanticsNode().boundsInRoot.top)
    }
}

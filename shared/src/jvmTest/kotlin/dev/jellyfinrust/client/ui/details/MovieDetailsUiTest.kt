package dev.jellyfinrust.client.ui.details

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import dev.jellyfinrust.client.data.ItemSource
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MovieDetailsUiTest {
    @Test
    fun resumeLabelWhenPartlyWatched() = runComposeUiTest {
        setContent { JellyfinTheme { MovieDetailsContent(movie("m1", positionTicks = 7_510_000_000), null, null, {}) {} } }
        onNodeWithTag("details.play").assertTextContains("Resume 12:31")
    }

    @Test
    fun resumeLabelForAPlayedItemWithAPosition() = runComposeUiTest {
        val rewatched = movie("m1").copy(userData = UserItemDataDto(playbackPositionTicks = 250_000_000, played = true))
        setContent { JellyfinTheme { MovieDetailsContent(rewatched, null, null, {}) {} } }
        onNodeWithTag("details.play").assertTextContains("Resume 0:25")
    }

    @Test
    fun restartShowsWithAResumePointAndPlaysFromTheStart() = runComposeUiTest {
        var restarted = 0
        var played = 0
        setContent { JellyfinTheme { MovieDetailsContent(movie("m1", positionTicks = 7_510_000_000), null, null, { played++ }, onRestart = { restarted++ }) {} } }
        onNodeWithTag("details.restart").performClick()
        assertEquals(1, restarted)
        assertEquals(0, played)
    }

    @Test
    fun noRestartWithoutAResumePoint() = runComposeUiTest {
        setContent { JellyfinTheme { MovieDetailsContent(movie("m1"), null, null, {}) {} } }
        onNodeWithTag("details.restart").assertDoesNotExist()
    }

    @Test
    fun playLabelWhenUnwatched() = runComposeUiTest {
        var played = 0
        setContent { JellyfinTheme { MovieDetailsContent(movie("m1"), null, null, { played++ }) {} } }
        onNodeWithTag("details.play").assertTextContains("Play")
        onNodeWithTag("details.play").performClick()
        assertEquals(1, played)
    }

    @Test
    fun missingOverviewAndYearRenders() = runComposeUiTest {
        setContent { JellyfinTheme { MovieDetailsContent(movie("m1", "Bare", year = null, runtime = null), null, null, {}) {} } }
        onNodeWithText("Bare").assertExists()
    }

    @Test
    fun showsOverviewAndRuntime() = runComposeUiTest {
        setContent { JellyfinTheme { MovieDetailsContent(movie("m1").copy(overview = "A test."), null, null, {}) {} } }
        onNodeWithText("A test.").assertExists()
        onNodeWithText("2020 · 1m").assertExists()
    }

    @Test
    fun onANarrowScreenTheDownloadButtonKeepsItsLabelOnOneLine() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                Box(Modifier.width(560.dp)) {
                    MovieDetailsContent(movie("m1", positionTicks = 290_000_000), null, null, {}) {
                        Button(onClick = {}, modifier = Modifier.testTag("details.download")) { Text("Download") }
                    }
                }
            }
        }
        val play = onNodeWithTag("details.play").getUnclippedBoundsInRoot()
        val download = onNodeWithTag("details.download").getUnclippedBoundsInRoot()
        assertEquals(play.bottom - play.top, download.bottom - download.top) // a squeezed button wraps its label onto a second line
    }

    @Test
    fun onAPhoneTheTitleAndOverviewKeepTheirWidthAndTheButtonsFit() = runComposeUiTest {
        val long = "An overview that wraps by words on a phone and never by letters. ".repeat(4)
        setContent {
            JellyfinTheme {
                Box(Modifier.size(400.dp, 800.dp)) {
                    MovieDetailsContent(movie("m1", positionTicks = 7_510_000_000).copy(overview = long), null, null, {}, onRestart = {}) {}
                }
            }
        }
        val title = onNodeWithTag("details.title").getUnclippedBoundsInRoot()
        val overview = onNodeWithTag("details.overview").getUnclippedBoundsInRoot()
        assertTrue(title.width >= 100.dp, "title is ${title.width} wide")
        assertTrue(overview.width >= 300.dp, "overview is ${overview.width} wide")
        assertTrue(onNodeWithTag("details.restart").getUnclippedBoundsInRoot().right <= 400.dp)
    }

    @Test
    fun aSwipeDownRefreshesInPlace() = runComposeUiTest {
        var answer = CompletableDeferred(movie("m1", "Old name"))
        val model = MovieDetailsModel(ItemSource { answer.await() }, "m1")
        setContent { JellyfinTheme { MovieDetailsScreen(model, { null }, { null }, {}, {}) {} } }
        waitUntil { onAllNodes(hasText("Old name")).fetchSemanticsNodes().isNotEmpty() }
        answer = CompletableDeferred()
        onNodeWithTag("screen.movie").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }
        waitUntil { onAllNodes(hasTestTag("refresh.running")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Old name").assertExists()
        answer.complete(movie("m1", "New name"))
        waitUntil { onAllNodes(hasText("New name")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { onAllNodes(hasTestTag("refresh.idle")).fetchSemanticsNodes().isNotEmpty() }
    }
}

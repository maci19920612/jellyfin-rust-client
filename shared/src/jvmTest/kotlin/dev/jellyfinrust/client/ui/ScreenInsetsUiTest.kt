package dev.jellyfinrust.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.data.LatestRow
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.ui.downloads.DownloadsContent
import dev.jellyfinrust.client.ui.downloads.DownloadsState
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.series
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.LocalContentInsets
import dev.jellyfinrust.client.ui.details.MovieDetailsContent
import dev.jellyfinrust.client.ui.details.SeriesData
import dev.jellyfinrust.client.ui.details.SeriesDetailsContent
import dev.jellyfinrust.client.ui.home.HomeContent
import dev.jellyfinrust.client.ui.library.LibraryContent
import dev.jellyfinrust.client.ui.library.LibraryState
import dev.jellyfinrust.client.ui.login.LoginContent
import dev.jellyfinrust.client.ui.login.LoginForm
import dev.jellyfinrust.client.ui.login.LoginState
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.testing.FakeKeyValueDao
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.settings.SettingDetailsScreen
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The app draws behind the system bars; each screen pads its first and last items with
 * [LocalContentInsets] so nothing interactive stays under them. Fake insets of 120 dp at the top and 90 dp at the bottom.
 */
@OptIn(ExperimentalTestApi::class)
class ScreenInsetsUiTest {
    private val top = 120.dp
    private val bottom = 90.dp
    private val height = 700.dp

    private fun ComposeUiTest.screen(height: androidx.compose.ui.unit.Dp = this@ScreenInsetsUiTest.height, content: @androidx.compose.runtime.Composable () -> Unit) = setContent {
        JellyfinTheme {
            CompositionLocalProvider(LocalContentInsets provides PaddingValues(top = top, bottom = bottom)) {
                Box(Modifier.size(400.dp, height)) { content() }
            }
        }
    }

    @Test
    fun homeKeepsItsFirstAndLastSectionsClear() = runComposeUiTest {
        val libs = (1..6).map { BaseItemDto(id = "l$it", name = "Lib $it", type = "CollectionFolder", collectionType = "movies") }
        val data = HomeData(emptyList(), libs.map { LatestRow(it, listOf(movie("m${it.id}"))) }, libs)
        screen { HomeContent(Loadable.Ready(data), { null }, {}, {}) }
        assertTrue(onNodeWithText("My Media").getUnclippedBoundsInRoot().top >= top, "My Media starts too high")
        onNodeWithTag("home.list").performScrollToIndex(6) // My Media, then the six latest rows
        waitForIdle()
        val last = onNodeWithText("Recently Added in Lib 6").getUnclippedBoundsInRoot()
        assertTrue(last.top < height - bottom, "the last section: $last")
        val poster = onNodeWithTag("poster.Movie ml6", useUnmergedTree = true)
        assertTrue(poster.getUnclippedBoundsInRoot().bottom <= height - bottom, "the last poster sits under the bar: ${poster.getUnclippedBoundsInRoot()}")
    }

    @Test
    fun libraryKeepsItsTitleAndLastRowClear() = runComposeUiTest {
        val items = (1..40).map { movie("m$it") }
        screen { LibraryContent("Movies", LibraryState(items, endReached = true), rememberLazyGridState(), { null }, {}, {}, {}) }
        assertTrue(onNodeWithText("Movies").getUnclippedBoundsInRoot().top >= top, "the title starts too high")
        onNodeWithTag("library.grid").performScrollToNode(hasTestTag("poster.Movie m40"))
        assertTrue(onNodeWithTag("poster.Movie m40").getUnclippedBoundsInRoot().bottom <= height - bottom, "the last row sits under the bar")
    }

    @Test
    fun seriesKeepsItsHeaderAndLastEpisodeClear() = runComposeUiTest {
        val seasons = listOf(BaseItemDto(id = "season-1", name = "Season 1", type = "Season"))
        val episodes = (1..20).map { episode("e$it", number = it) }
        val data = SeriesData(series("s1", "Test Show"), seasons, "season-1", Loadable.Ready(episodes))
        screen { SeriesDetailsContent(data, { null }, {}, {}) }
        assertTrue(onNodeWithTag("details.title").getUnclippedBoundsInRoot().top >= top)
        onNodeWithTag("screen.series").performScrollToNode(hasTestTag("episode.e20"))
        assertTrue(onNodeWithTag("episode.e20").getUnclippedBoundsInRoot().bottom <= height - bottom, "the last episode sits under the bar")
    }

    @Test
    fun movieKeepsItsHeaderAndOverviewClear() = runComposeUiTest {
        val item = movie("m1").copy(overview = "An overview. ".repeat(200))
        screen { MovieDetailsContent(item, null, null, {}) {} }
        assertTrue(onNodeWithTag("details.title").getUnclippedBoundsInRoot().top >= top)
        onNodeWithTag("screen.movie").performTouchInput { repeat(6) { swipeUp() } }
        assertTrue(onNodeWithTag("details.overview").getUnclippedBoundsInRoot().bottom <= height - bottom, "the overview ends under the bar")
    }

    @Test
    fun downloadsKeepTheirTitleAndLastRowClear() = runComposeUiTest {
        val rows = (1..20).map { downloadRow("d$it", DownloadState.Done) }
        screen { DownloadsContent(DownloadsState(movies = rows), { null }, emptySet(), {}, {}, {}, {}, {}, {}, {}) }
        assertTrue(onNodeWithText("Downloads").getUnclippedBoundsInRoot().top >= top, "the title starts too high")
        onNode(hasScrollAction()).performScrollToNode(hasTestTag("downloads.movie.d20"))
        assertTrue(onNodeWithTag("downloads.movie.d20").getUnclippedBoundsInRoot().bottom <= height - bottom, "the last row sits under the bar")
    }

    @Test
    fun settingsKeepTheirFirstAndLastOptionClear() = runComposeUiTest {
        val low = 360.dp // shorter than its content between the bars
        screen(height = low) { SettingDetailsScreen(Route.AfterEpisodeSetting, SettingsStore(FakeKeyValueDao(), CoroutineScope(Job()))) }
        assertTrue(onNodeWithTag("settings.afterEpisode.PlayNext").getUnclippedBoundsInRoot().top >= top, "the first option starts too high")
        onNodeWithTag("screen.settings.afterEpisode").performTouchInput { repeat(4) { swipeUp() } }
        assertTrue(onNodeWithTag("settings.afterEpisode.Exit").getUnclippedBoundsInRoot().bottom <= low - bottom, "the last option sits under the bar")
    }

    @Test
    fun loginKeepsItsCardAndButtonClearEvenWhenItScrolls() = runComposeUiTest {
        screen(height = 560.dp) { LoginContent(LoginForm(), LoginState(), {}) } // taller than what is left between the bars
        assertTrue(onNodeWithTag("login.card").getUnclippedBoundsInRoot().top >= top, "the card starts under the status bar")
        onNodeWithTag("screen.login").performTouchInput { repeat(4) { swipeUp() } }
        assertTrue(onNodeWithTag("login.submit").getUnclippedBoundsInRoot().bottom <= 560.dp - bottom, "Sign In sits under the bar")
    }

    @Test
    fun sideInsetsKeepContentOffTheEdges() = runComposeUiTest {
        // A cutout or a side bar in landscape: content keeps 40 dp off the left and 30 dp off the right.
        val items = (1..6).map { movie("m$it") }
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalContentInsets provides PaddingValues(start = 40.dp, end = 30.dp)) {
                    Box(Modifier.size(400.dp, 700.dp)) { LibraryContent("Movies", LibraryState(items, endReached = true), rememberLazyGridState(), { null }, {}, {}, {}) }
                }
            }
        }
        assertTrue(onNodeWithText("Movies").getUnclippedBoundsInRoot().left >= 40.dp, "the title starts under the cutout")
        assertTrue(onNodeWithTag("poster.Movie m1").getUnclippedBoundsInRoot().left >= 40.dp, "the first poster starts under the cutout")
    }
}

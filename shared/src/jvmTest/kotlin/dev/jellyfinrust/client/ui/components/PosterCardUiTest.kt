package dev.jellyfinrust.client.ui.components

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.testSession
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class PosterCardUiTest {
    @Test
    fun longTitleIsEllipsizedToOneLine() = runComposeUiTest {
        val title = "A very long movie title that cannot possibly fit on one line of a poster card"
        setContent { JellyfinTheme { PosterCard(title, "2020", null, null, false) {} } }
        val layouts = mutableListOf<TextLayoutResult>()
        val measured = onNodeWithText(title).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        assertEquals(true, measured)
        assertEquals(1, layouts.single().lineCount)
    }

    @Test
    fun missingImageShowsInitial() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("Zebra", null, null, null, false) {} } }
        onNodeWithText("Z").assertExists()
    }

    @Test
    fun progressBarShownWhenPartlyWatched() = runComposeUiTest {
        setContent { JellyfinTheme { PosterCard("M", null, null, 0.4f, false) {} } }
        onNodeWithTag("poster.progress").assertExists()
    }

    @Test
    fun posterModelUsesServerResizing() {
        assertEquals(
            "http://h/Items/m1/Images/Primary?fillWidth=300&fillHeight=450&quality=80&tag=tag-m1",
            posterModel(testSession, movie("m1"), widthPx = 300),
        )
    }

    @Test
    fun episodePosterUsesSeriesPoster() {
        assertEquals(
            "http://h/Items/s1/Images/Primary?fillWidth=300&fillHeight=450&quality=80&tag=tag-s1",
            posterModel(testSession, episode("e1"), widthPx = 300),
        )
    }

    @Test
    fun noImageNoModel() {
        assertNull(posterModel(testSession, movie("m1").copy(imageTags = emptyMap()), widthPx = 300))
    }

    @Test
    fun progressFromUserData() {
        assertEquals(0.5f, watchedFraction(movie("m1", positionTicks = 300_000_000, runtime = 600_000_000)))
        assertNull(watchedFraction(movie("m1")))
    }
}

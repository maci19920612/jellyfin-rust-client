package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class InsetsTest {
    private val values = PaddingValues(start = 1.dp, top = 2.dp, end = 3.dp, bottom = 4.dp)

    @Test
    fun paddingValuesAdd() {
        val sum = values + PaddingValues(start = 10.dp, top = 20.dp, end = 30.dp, bottom = 40.dp)
        assertEquals(11.dp, sum.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(22.dp, sum.calculateTopPadding())
        assertEquals(33.dp, sum.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(44.dp, sum.calculateBottomPadding())
    }

    @Test
    fun withoutTopKeepsTheOtherSides() {
        val p = values.withoutTop()
        assertEquals(0.dp, p.calculateTopPadding())
        assertEquals(4.dp, p.calculateBottomPadding())
        assertEquals(1.dp, p.calculateLeftPadding(LayoutDirection.Ltr))
    }

    @Test
    fun scrimsCoverExactlyTheBars() = runComposeUiTest {
        setContent { Box(Modifier.size(400.dp, 800.dp)) { SystemBarScrims(WindowInsets(left = 5.dp, top = 24.dp, right = 6.dp, bottom = 48.dp)) } }
        assertEquals(24.dp, onNodeWithTag("scrim.top").getUnclippedBoundsInRoot().height)
        assertEquals(48.dp, onNodeWithTag("scrim.bottom").getUnclippedBoundsInRoot().height)
        assertEquals(5.dp, onNodeWithTag("scrim.start").getUnclippedBoundsInRoot().width)
        assertEquals(6.dp, onNodeWithTag("scrim.end").getUnclippedBoundsInRoot().width)
    }

    @Test
    fun theSideScrimsStopAtTheTopAndBottomBandsSoCornersAreNotDarkenedTwice() = runComposeUiTest {
        setContent { Box(Modifier.size(400.dp, 700.dp)) { SystemBarScrims(WindowInsets(left = 5.dp, top = 24.dp, right = 6.dp, bottom = 48.dp)) } }
        val start = onNodeWithTag("scrim.start").getUnclippedBoundsInRoot()
        assertEquals(24.dp, start.top)
        assertEquals(700.dp - 48.dp, start.bottom)
        val end = onNodeWithTag("scrim.end").getUnclippedBoundsInRoot()
        assertEquals(24.dp, end.top)
        assertEquals(700.dp - 48.dp, end.bottom)
    }

    @Test
    fun noScrimsWhileTheBarsAreHidden() = runComposeUiTest {
        setContent { Box(Modifier.size(400.dp, 800.dp)) { SystemBarScrims(WindowInsets(0)) } }
        assertEquals(0, onNodeWithTag("scrim.top").fetchSemanticsNode().size.height)
        assertEquals(0, onNodeWithTag("scrim.bottom").fetchSemanticsNode().size.height)
    }
}

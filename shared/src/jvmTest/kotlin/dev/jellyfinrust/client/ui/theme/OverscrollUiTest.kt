package dev.jellyfinrust.client.ui.theme

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.jellyfinrust.client.testing.PulledPastTheEnd
import kotlin.test.Test
import kotlin.test.assertEquals

/** The theme turns the overscroll effect of everything that scrolls on and off, also while it is shown. */
@OptIn(ExperimentalTestApi::class)
class OverscrollUiTest {
    private val list = Modifier.size(200.dp).testTag("list")

    private fun check(pull: TouchInjectionScope.() -> Unit = { swipeDown() }, scrolling: @Composable () -> Unit) = runComposeUiTest {
        val platform = PulledPastTheEnd()
        var on by mutableStateOf(false)
        setContent { CompositionLocalProvider(LocalOverscrollFactory provides platform) { JellyfinTheme(overscrollEffects = on) { scrolling() } } }
        for (expected in listOf(false, true, false, true)) {
            runOnIdle { on = expected; platform.pulled = false }
            onNodeWithTag("list").performTouchInput(pull)
            assertEquals(expected, runOnIdle { platform.pulled })
        }
    }

    @Test
    fun aList() = check { LazyColumn(list) { items(20) { Box(Modifier.size(50.dp)) } } }

    @Test
    fun aRow() = check({ swipeRight() }) { LazyRow(list) { items(20) { Box(Modifier.size(50.dp)) } } }

    @Test
    fun aGrid() = check { LazyVerticalGrid(GridCells.Fixed(2), list) { items(20) { Box(Modifier.size(50.dp)) } } }

    @Test
    fun aScrollingScreen() = check { Column(list.verticalScroll(rememberScrollState())) { Box(Modifier.size(100.dp, 800.dp)) } }

    @Test
    fun aMenu() = check({ swipeDown(startY = height * 0.2f) }) { // not from the padding above its items
        Box { DropdownMenu(expanded = true, onDismissRequest = {}, Modifier.heightIn(max = 200.dp).testTag("list")) { Box(Modifier.size(150.dp, 800.dp)) } }
    }

    @Test
    fun aDialog() = check { Dialog(onDismissRequest = {}) { LazyColumn(list) { items(20) { Box(Modifier.size(50.dp)) } } } }
}

package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class NavShellUiTest {
    private val visited = mutableListOf<String>()
    private val back = mutableStateOf<(() -> Unit)?>(null)
    private val backEnabled = mutableStateOf(false)

    private fun ComposeUiTest.shell(width: Int) = setContent {
        JellyfinTheme {
            Box(Modifier.size(width.dp, 700.dp)) {
                NavShell(
                    backHandler = { enabled, onBack -> backEnabled.value = enabled; back.value = onBack },
                    navigation = { modifier, close ->
                        Sidebar(true, false, 0, { visited += "home"; close() }, { visited += "downloads"; close() }, { visited += "signOut"; close() }, modifier = modifier) {
                            SidebarItem(AppIcons.Movie, "Movies", false, { visited += "movies"; close() }, "nav.library.Movies")
                        }
                    },
                    barExtra = { Text("extra", Modifier.testTag("bar.extra")) },
                ) { Box(Modifier.fillMaxSize().testTag("content")) }
            }
        }
    }

    @Test
    fun wideWindowShowsThePermanentSidebarAndNoMenuButton() = runComposeUiTest {
        shell(1000)
        onNodeWithTag("sidebar").assertExists()
        onNodeWithTag("nav.menu").assertDoesNotExist()
        onNodeWithTag("bar.extra").assertDoesNotExist()
        onNodeWithTag("content").assertExists()
    }

    @Test
    fun narrowWindowHidesTheSidebarBehindAHamburger() = runComposeUiTest {
        shell(400)
        onNodeWithTag("nav.menu").assertExists()
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("bar.extra").assertExists()
        onNodeWithTag("content").assertExists()
    }

    @Test
    fun hamburgerOpensTheSameNavigationAndChoosingClosesIt() = runComposeUiTest {
        shell(400)
        onNodeWithTag("nav.menu").performClick()
        waitForIdle()
        onNodeWithTag("sidebar").assertExists()
        onNodeWithTag("nav.home").assertExists()
        onNodeWithTag("nav.library.Movies").assertExists()
        onNodeWithTag("nav.downloads").assertExists()
        onNodeWithTag("nav.signOut").assertExists()
        onNodeWithTag("nav.library.Movies").performClick()
        mainClock.advanceTimeBy(1000)
        assertEquals(listOf("movies"), visited)
        onNodeWithTag("sidebar").assertDoesNotExist()
    }

    @Test
    fun backClosesAnOpenDrawerAndIsOnlyTakenWhileItIsOpen() = runComposeUiTest {
        shell(400)
        assertEquals(false, backEnabled.value)
        onNodeWithTag("nav.menu").performClick()
        waitForIdle()
        assertEquals(true, backEnabled.value)
        runOnIdle { back.value!!() }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
        assertEquals(false, backEnabled.value)
    }

    @Test
    fun widePermanentSidebarNeverTakesBack() = runComposeUiTest {
        shell(1000)
        assertEquals(false, backEnabled.value)
    }
}

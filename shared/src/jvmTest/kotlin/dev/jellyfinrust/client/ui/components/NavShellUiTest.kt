package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.height
import kotlin.test.assertTrue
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

    private val contentInsets = mutableStateOf(PaddingValues(0.dp))

    private fun ComposeUiTest.shell(width: Int, insets: WindowInsets = WindowInsets(0)) = setContent {
        JellyfinTheme {
            Box(Modifier.size(width.dp, 700.dp)) {
                NavShell(
                    insets = insets,
                    backHandler = { enabled, onBack -> backEnabled.value = enabled; back.value = onBack },
                    navigation = { modifier, close, sideInsets ->
                        Sidebar(true, false, 0, { visited += "home"; close() }, { visited += "downloads"; close() }, { visited += "signOut"; close() }, modifier = modifier, insets = sideInsets) {
                            SidebarItem(AppIcons.Movie, "Movies", false, { visited += "movies"; close() }, "nav.library.Movies")
                        }
                    },
                    barExtra = { Text("extra", Modifier.testTag("bar.extra")) },
                ) { contentInsets.value = LocalContentInsets.current; Box(Modifier.fillMaxSize().testTag("content")) }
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

    private val fake = WindowInsets(left = 10.dp, top = 24.dp, right = 12.dp, bottom = 48.dp)

    @Test
    fun theNarrowBarKeepsClearOfTheStatusBarAndPassesTheRestToTheContent() = runComposeUiTest {
        shell(400, fake)
        val menu = onNodeWithTag("nav.menu").getUnclippedBoundsInRoot()
        assertTrue(menu.top >= 24.dp, "the hamburger starts at ${menu.top}")
        assertTrue(menu.left >= 10.dp, "the hamburger starts at ${menu.left}")
        val bar = onNodeWithTag("nav.bar").getUnclippedBoundsInRoot()
        assertEquals(24.dp, bar.top) // below the status bar
        assertEquals(48.dp, bar.height)
        val padding = contentInsets.value
        assertEquals(0.dp, padding.calculateTopPadding()) // the bar already covers it
        assertEquals(48.dp, padding.calculateBottomPadding())
        assertEquals(10.dp, padding.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(12.dp, padding.calculateRightPadding(LayoutDirection.Ltr))
    }

    @Test
    fun theDrawerKeepsItsEntriesClearOfTheBars() = runComposeUiTest {
        shell(400, fake)
        onNodeWithTag("nav.menu").performClick()
        waitForIdle()
        val home = onNodeWithTag("nav.home").getUnclippedBoundsInRoot()
        val signOut = onNodeWithTag("nav.signOut").getUnclippedBoundsInRoot()
        assertTrue(home.top >= 24.dp, "Home starts at ${home.top}")
        assertTrue(signOut.bottom <= 700.dp - 48.dp, "Sign out ends at ${signOut.bottom}")
    }

    @Test
    fun theWideSidebarKeepsClearOfTheBarsAndTheContentOfTheRest() = runComposeUiTest {
        shell(1000, fake)
        val home = onNodeWithTag("nav.home").getUnclippedBoundsInRoot()
        val signOut = onNodeWithTag("nav.signOut").getUnclippedBoundsInRoot()
        assertTrue(home.top >= 24.dp, "Home starts at ${home.top}")
        assertTrue(home.left >= 10.dp, "Home starts at ${home.left}")
        assertTrue(signOut.bottom <= 700.dp - 48.dp, "Sign out ends at ${signOut.bottom}")
        val padding = contentInsets.value
        assertEquals(24.dp, padding.calculateTopPadding())
        assertEquals(48.dp, padding.calculateBottomPadding())
        assertEquals(0.dp, padding.calculateLeftPadding(LayoutDirection.Ltr)) // the sidebar took it
        assertEquals(12.dp, padding.calculateRightPadding(LayoutDirection.Ltr))
    }
}

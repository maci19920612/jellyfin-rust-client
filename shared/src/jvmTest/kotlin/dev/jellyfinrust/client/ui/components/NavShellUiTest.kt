package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.down
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.up
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalTestApi::class)
class NavShellUiTest {
    private val visited = mutableListOf<String>()
    private val back = mutableStateOf<(() -> Unit)?>(null)
    private val backEnabled = mutableStateOf(false)

    private val contentInsets = mutableStateOf(PaddingValues(0.dp))

    private fun ComposeUiTest.shell(width: Int, insets: WindowInsets = WindowInsets(0), topLevel: Boolean = true, title: String? = null) = setContent {
        JellyfinTheme {
            Box(Modifier.size(width.dp, 700.dp)) {
                NavShell(
                    title = title,
                    insets = insets,
                    topLevel = topLevel,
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
    fun aScreensNameTakesThePlaceOfTheAppsNameInTheNarrowBar() = runComposeUiTest {
        shell(400, title = "Settings")
        onNodeWithTag("nav.menu").assertExists()
        onNodeWithTag("screen.title").assertTextEquals("Settings").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        onNodeWithText(AppInfo.NAME).assertDoesNotExist()
    }

    @Test
    fun aDeeperScreensNameIsInTheNarrowBarToo() = runComposeUiTest {
        shell(400, topLevel = false, title = "When an episode ends")
        onNodeWithTag("nav.menu").assertDoesNotExist()
        onNodeWithTag("screen.title").assertExists()
    }

    @Test
    fun withoutANameTheNarrowBarShowsTheApps() = runComposeUiTest {
        shell(400)
        onNodeWithText(AppInfo.NAME).assertExists()
        onNodeWithTag("screen.title").assertDoesNotExist()
    }

    @Test
    fun aLongNameWrapsInsideTheBarWhichGrowsWithIt() = runComposeUiTest {
        shell(300, title = "A name that is much too long for the bar of a very narrow window, however small its letters are")
        val bar = onNodeWithTag("nav.bar").getUnclippedBoundsInRoot()
        val name = onNodeWithTag("screen.title").getUnclippedBoundsInRoot()
        assertTrue(name.right <= bar.right && name.top >= bar.top && name.bottom <= bar.bottom, "$name is not in $bar")
        assertTrue(bar.bottom - bar.top > 48.dp, "$bar")
        assertTrue(onNodeWithTag("content").getUnclippedBoundsInRoot().top >= bar.bottom)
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

    @Test
    fun crossingTheBreakpointKeepsTheScreenItsStateAndItsScroll() = runComposeUiTest {
        val width = mutableStateOf(400)
        var launches = 0
        var scroll: ScrollState? = null
        setContent {
            JellyfinTheme {
                Box(Modifier.size(width.value.dp, 700.dp)) {
                    NavShell(
                        backHandler = { _, _ -> },
                        navigation = { modifier, _, sideInsets -> Sidebar(true, false, 0, {}, {}, {}, modifier = modifier, insets = sideInsets) },
                    ) {
                        LaunchedEffect(Unit) { launches++ }
                        val state = rememberScrollState().also { scroll = it }
                        Column(Modifier.fillMaxSize().verticalScroll(state).testTag("content")) { repeat(60) { Text("Row $it", Modifier.height(40.dp)) } }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { runBlocking { scroll!!.scrollTo(500) } }
        width.value = 1000
        waitForIdle()
        onNodeWithTag("sidebar").assertExists()
        width.value = 400
        waitForIdle()
        onNodeWithTag("nav.menu").assertExists()
        assertEquals(1, launches, "the screen was rebuilt")
        assertEquals(500, scroll!!.value)
    }

    @Test
    fun theDrawerShowsItsEntriesAsSoonAsItIsBeingDraggedOpen() = runComposeUiTest {
        shell(400)
        onNodeWithTag("nav.home").assertDoesNotExist()
        onNodeWithTag("content").performTouchInput {
            down(Offset(2f, 300f))
            moveTo(Offset(60f, 300f))
            moveTo(Offset(100f, 300f)) // less than half of the 280 dp sheet: still heading for closed
        }
        waitForIdle()
        onNodeWithTag("nav.home").assertExists()
        onNodeWithTag("content").performTouchInput { up() }
    }

    @Test
    fun theHamburgerReportsWhetherTheDrawerIsOpenAndTakesFocusBackWhenItCloses() = runComposeUiTest {
        shell(400)
        fun state() = onNodeWithTag("nav.menu").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        assertEquals("Collapsed", state())
        onNodeWithTag("nav.menu").performClick()
        waitForIdle()
        assertEquals("Expanded", state())
        onNodeWithTag("nav.home").performClick()
        mainClock.advanceTimeBy(1000)
        assertEquals("Collapsed", state())
        onNodeWithTag("nav.menu").assertIsFocused()
    }

    @Test
    fun escapeClosesTheDrawerToo() = runComposeUiTest {
        shell(400)
        onNodeWithTag("nav.menu").performClick()
        waitForIdle()
        onNodeWithTag("nav.menu").requestFocus()
        onNodeWithTag("nav.menu").performKeyInput { pressKey(Key.Escape) }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
    }

    @Test
    fun belowATopLevelScreenThereIsNoHamburgerAndNoSwipeDrawer() = runComposeUiTest {
        shell(400, topLevel = false)
        onNodeWithTag("nav.menu").assertDoesNotExist()
        onNodeWithTag("bar.extra").assertExists() // the back arrow still leads the bar
        onNodeWithTag("content").performTouchInput {
            down(Offset(2f, 300f))
            moveTo(Offset(100f, 300f))
            moveTo(Offset(250f, 300f))
            up()
        }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("nav.home").assertDoesNotExist()
    }

    @Test
    fun wideWindowsKeepTheSidebarOnEveryScreen() = runComposeUiTest {
        shell(1000, topLevel = false)
        onNodeWithTag("sidebar").assertExists()
    }

    @Test
    fun anOpenDrawerClosesWhenTheScreenBecomesOneBelowTheTopLevel() = runComposeUiTest {
        val topLevel = mutableStateOf(true)
        setContent {
            JellyfinTheme {
                Box(Modifier.size(400.dp, 700.dp)) {
                    NavShell(
                        topLevel = topLevel.value,
                        backHandler = { _, _ -> },
                        navigation = { modifier, _, sideInsets -> Sidebar(true, false, 0, {}, {}, {}, modifier = modifier, insets = sideInsets) },
                    ) { Box(Modifier.fillMaxSize().testTag("content")) }
                }
            }
        }
        onNodeWithTag("nav.menu").performClick()
        waitForIdle()
        onNodeWithTag("sidebar").assertExists()
        topLevel.value = false // a movie opened from under the drawer
        mainClock.advanceTimeBy(1000)
        waitForIdle()
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("nav.menu").assertDoesNotExist()
    }
}

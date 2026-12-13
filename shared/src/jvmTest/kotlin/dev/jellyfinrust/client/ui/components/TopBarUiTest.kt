package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TopBarUiTest {
    private val clicks = mutableListOf<String>()

    private fun links(count: Int = 2, selected: Int = 0) = List(count) { i ->
        NavLink("Library $i", AppIcons.Movie, selected = i == selected, tag = "nav.library.$i") { clicks += "library $i" }
    } + NavLink("Downloads", AppIcons.Download, selected = false, tag = "nav.downloads") { clicks += "downloads" }

    private fun ComposeUiTest.bar(
        width: Dp = 1000.dp,
        links: List<NavLink> = links(),
        onBack: (() -> Unit)? = null,
    ) = setContent {
        JellyfinTheme {
            Box(Modifier.width(width)) {
                TopBar(links, onHome = { clicks += "home" }, onSignOut = { clicks += "sign out" }, onBack = onBack)
            }
        }
    }

    private fun SemanticsNodeInteraction.click() = apply { performClick() }

    @Test
    fun theBarIsTheWebClientsHeader() = runComposeUiTest {
        bar()
        onNodeWithTag("topbar").assertHeightIsEqualTo(48.dp)
        onNodeWithTag("nav.home").assertTextContains(AppInfo.NAME).click()
        onNodeWithTag("nav.library.1").assertIsDisplayed().assertTextContains("Library 1")
        onNodeWithTag("nav.downloads").assertIsDisplayed().click()
        onNodeWithTag("nav.user").assertContentDescriptionEquals("User menu")
        assertEquals(listOf("home", "downloads"), clicks)
    }

    @Test
    fun theCurrentPlaceIsTheSelectedLink() = runComposeUiTest {
        bar(links = links(selected = 1))
        onNodeWithTag("nav.library.1").assertIsSelected()
        onNodeWithTag("nav.library.0").assertIsNotSelected()
    }

    @Test
    fun backShowsOnlyWhereThereIsSomewhereToGoBackTo() = runComposeUiTest {
        var back = 0
        var canGoBack by mutableStateOf(false)
        setContent {
            JellyfinTheme { TopBar(links(), onHome = {}, onSignOut = {}, onBack = if (canGoBack) ({ back++ }) else null) }
        }
        onNodeWithTag("nav.back").assertDoesNotExist()
        canGoBack = true
        onNodeWithTag("nav.back").assertContentDescriptionEquals("Back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun theUserMenuSignsOut() = runComposeUiTest {
        bar()
        onNodeWithTag("nav.signOut").assertDoesNotExist()
        onNodeWithTag("nav.user").performClick()
        onNodeWithTag("nav.signOut").assertIsDisplayed().assertTextContains("Sign out").performClick()
        assertEquals(listOf("sign out"), clicks)
        onNodeWithTag("nav.signOut").assertDoesNotExist()
    }

    @Test
    fun aNarrowWindowMovesTheLinksIntoTheUserMenu() = runComposeUiTest {
        bar(width = 500.dp, links = links(selected = 1))
        onNodeWithTag("nav.library.0").assertDoesNotExist()
        onNodeWithTag("nav.user").performClick()
        onNodeWithTag("nav.library.1").assertIsDisplayed().assertIsSelected()
        onNodeWithTag("nav.signOut").assertIsDisplayed()
        onNodeWithTag("nav.downloads").performClick()
        assertEquals(listOf("downloads"), clicks)
        onNodeWithTag("nav.signOut").assertDoesNotExist()
    }

    @Test
    fun manyLibrariesStayReachable() = runComposeUiTest {
        bar(links = links(count = 30))
        onNodeWithTag("nav.user").assertIsDisplayed()
        onNodeWithTag("nav.downloads").performScrollTo().assertIsDisplayed()
    }
}


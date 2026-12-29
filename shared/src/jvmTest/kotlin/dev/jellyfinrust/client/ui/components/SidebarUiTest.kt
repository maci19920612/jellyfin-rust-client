package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SidebarUiTest {
    @Test
    fun manyLibrariesScrollAndKeepDownloadsAndSignOutReachable() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                Box(Modifier.height(500.dp)) {
                    Sidebar(true, false, 0, {}, {}, {}) {
                        repeat(30) { SidebarItem(AppIcons.Movie, "Library $it", false, {}, "nav.library.$it") }
                    }
                }
            }
        }
        onNodeWithTag("nav.downloads").assertIsDisplayed()
        onNodeWithTag("nav.settings").assertIsDisplayed()
        onNodeWithTag("nav.signOut").assertIsDisplayed()
        onNodeWithTag("nav.library.29").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun onALowScreenWithALargeFontEveryEntryIsReachedByScrolling() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.5f)) {
                    Box(Modifier.size(220.dp, 312.dp)) {
                        Sidebar(true, false, 0, {}, {}, {}) { repeat(3) { SidebarItem(AppIcons.Movie, "Library $it", false, {}, "nav.library.$it") } }
                    }
                }
            }
        }
        val whole = onNodeWithTag("nav.home").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        for (tag in listOf("nav.library.0", "nav.library.2", "nav.downloads", "nav.settings", "nav.signOut", "nav.home")) {
            onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            onNodeWithTag(tag).getUnclippedBoundsInRoot().let { assertEquals(whole, it.bottom - it.top, tag) }
        }
    }

    @Test
    fun downloadsShowsTheActiveCount() = runComposeUiTest {
        setContent { JellyfinTheme { Sidebar(false, false, 2, {}, {}, {}) } }
        onNodeWithTag("nav.downloads").assertTextEquals("Downloads (2)")
    }

    @Test
    fun noCountWhenNothingIsActive() = runComposeUiTest {
        setContent { JellyfinTheme { Sidebar(false, false, 0, {}, {}, {}) } }
        onNodeWithTag("nav.downloads").assertTextEquals("Downloads")
    }
}

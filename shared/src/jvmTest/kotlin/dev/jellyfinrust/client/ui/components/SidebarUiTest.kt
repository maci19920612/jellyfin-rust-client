package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test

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
        onNodeWithTag("nav.signOut").assertIsDisplayed()
        onNodeWithTag("nav.library.29").performScrollTo().assertIsDisplayed()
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

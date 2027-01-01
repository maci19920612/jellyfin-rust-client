package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class OfflineIndicatorUiTest {
    private val message = "Offline mode: only downloaded items can be played"

    @Test
    fun itShowsOnlyWhileOfflineAndTakesNoRoomOtherwise() = runComposeUiTest {
        var offline by mutableStateOf(false)
        setContent { JellyfinTheme { OfflineIndicator(offline) } }
        onNodeWithText(message).assertDoesNotExist()
        onNodeWithTag("offline.region").assertHeightIsEqualTo(0.dp)
        offline = true
        onNodeWithText(message).assertIsDisplayed()
        offline = false
        onNodeWithText(message).assertDoesNotExist()
        onNodeWithTag("offline.region").assertHeightIsEqualTo(0.dp)
    }

    @Test
    fun itIsAnnouncedPolitelyToScreenReaders() = runComposeUiTest {
        // The region is always there, so the message appearing inside it is a change of the region itself.
        var offline by mutableStateOf(false)
        setContent { JellyfinTheme { OfflineIndicator(offline) } }
        val isMerging = SemanticsMatcher("merges its descendants") { it.config.isMergingSemanticsOfDescendants }
        val region = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        onNodeWithTag("offline.region").assert(region).assert(isMerging.not())
        offline = true
        // The text is the region's own (merged), which iOS needs to announce it.
        onNodeWithTag("offline.region").assert(region).assert(hasText(message))
    }

    @Test
    fun itsTextKeepsClearOfTheBarsWhileItsBackgroundReachesBehindThem() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                Box(Modifier.size(700.dp, 300.dp)) {
                    OfflineIndicator(true, insets = PaddingValues(start = 40.dp, top = 24.dp, end = 30.dp, bottom = 48.dp))
                }
            }
        }
        val strip = onNodeWithTag("offline.region").getUnclippedBoundsInRoot()
        assertEquals(0.dp, strip.top)
        assertEquals(700.dp, strip.right - strip.left)
        val text = onNodeWithText(message, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(text.top >= 24.dp, "the text starts at ${text.top}, under the status bar")
        assertTrue(text.left >= 40.dp, "the text starts at ${text.left}, under a side bar")
        assertTrue(strip.bottom - text.bottom < 48.dp, "the bottom inset is not the strip's to keep clear of")
    }

    @Test
    fun aNarrowPhoneWrapsTheTextInsteadOfCuttingIt() = runComposeUiTest {
        setContent { JellyfinTheme { Box(Modifier.size(240.dp, 300.dp)) { OfflineIndicator(true) } } }
        val text = onNodeWithText(message, useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(text.right <= 240.dp - 24.dp, "the text ends at ${text.right}")
        assertTrue(text.bottom - text.top > 24.dp, "the text is on one line, ${text.bottom - text.top} high")
    }

    @Test
    fun localNetworkDeniedShowsAllowActionAndThenOpenSettings() = runComposeUiTest {
        var permanent by mutableStateOf(false)
        var clicks = 0
        setContent {
            JellyfinTheme {
                OfflineIndicator(
                    offline = true,
                    localNetworkDenied = true,
                    localNetworkPermanentlyDenied = permanent,
                    onLocalNetworkAction = { clicks++ },
                )
            }
        }
        val region = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val isMerging = SemanticsMatcher("merges its descendants") { it.config.isMergingSemanticsOfDescendants }
        onNodeWithTag("offline.region")
            .assert(region)
            .assert(isMerging.not())
            .assert(hasAnyDescendant(hasText("Your server is on the local network. Android needs your permission to reach it.")))
        onNodeWithTag("offline.localNetworkAction").assertIsDisplayed().assert(hasText("Allow")).performClick()
        assertEquals(1, clicks)

        permanent = true
        waitForIdle()
        onNodeWithTag("offline.region")
            .assert(hasAnyDescendant(hasText("Android blocks access to your server on the local network. Allow Nearby devices in the app's permissions.")))
        onNodeWithTag("offline.localNetworkAction").assertIsDisplayed().assert(hasText("Open Settings")).performClick()
        assertEquals(2, clicks)
    }
}

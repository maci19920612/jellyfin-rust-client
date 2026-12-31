package dev.jellyfinrust.client.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.playback.TakenOver
import dev.jellyfinrust.client.playback.TakenOverBy
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TakenOverDialogUiTest {
    private val playback = TakenOver("Dune", TakenOverBy("Living Room TV", "Jellyfin Web"))

    @Test
    fun saysWhatPlaysWhereAndOkClosesIt() = runComposeUiTest {
        var shown by mutableStateOf<TakenOver?>(playback)
        setContent { JellyfinTheme { shown?.let { TakenOverDialog(it) { shown = null } } } }
        // A screen reader is told of a dialog, its title is a heading and the button a button.
        onNodeWithText("Playback continued on another device").assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assert(hasAnyAncestor(isDialog()))
        onNodeWithText("“Dune” is now playing on Living Room TV (Jellyfin Web).").assertIsDisplayed()
        onNodeWithText("OK").assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        assertEquals(null, shown)
    }

    @Test
    fun enterAndEscapeCloseItWithoutAClickFirst() = runComposeUiTest {
        var shown by mutableStateOf(true)
        setContent { JellyfinTheme { if (shown) TakenOverDialog(playback) { shown = false } } }
        for (key in listOf(Key.Enter, Key.Escape)) {
            shown = true
            onNodeWithTag("takenOver.ok").assertIsFocused().performKeyInput { pressKey(key) }
            waitForIdle()
            assertEquals(false, shown, key.toString())
        }
    }

    @Test
    fun longNamesLeaveTheButtonInReach() = runComposeUiTest {
        val long = TakenOver("Word ".repeat(200), TakenOverBy("x".repeat(3_000), "y".repeat(3_000)))
        setContent { JellyfinTheme { TakenOverDialog(long) {} } }
        onNodeWithText("Playback continued on another device").assertIsDisplayed()
        onNodeWithTag("takenOver.text").assertIsDisplayed()
        onNodeWithTag("takenOver.ok").assertIsDisplayed()
    }
}

package dev.jellyfinrust.client.ui.login

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.components.LocalImeInsets
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertTrue

/** Insets whose bottom (the keyboard) is state-backed, as WindowInsets.ime is when the keyboard opens. */
private class KeyboardInsets(private val bottomPx: () -> Int) : WindowInsets {
    override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getTop(density: Density) = 0
    override fun getRight(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getBottom(density: Density) = bottomPx()
}

/** The keyboard must not cover the focused field when the form is taller than what is left above it. */
@OptIn(ExperimentalTestApi::class)
class LoginImeUiTest {
    private fun ComposeUiTest.keyboardOver(width: Dp, height: Dp, keyboard: Dp, field: String) {
        val bottom = mutableIntStateOf(0)
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalImeInsets provides KeyboardInsets { bottom.intValue }) {
                    Box(Modifier.size(width, height)) { LoginContent(LoginForm(), LoginState(), {}) }
                }
            }
        }
        onNodeWithTag(field).performClick()
        waitForIdle()
        bottom.intValue = keyboard.value.toInt() // density 1 in tests: dp = px
        waitForIdle()
        mainClock.advanceTimeBy(2000)
        waitForIdle()
        val bounds = onNodeWithTag(field).getUnclippedBoundsInRoot()
        // The line being typed (the field's middle) is above the keyboard, not under it.
        val middle = (bounds.top + bounds.bottom) / 2
        assertTrue(middle <= height - keyboard, "$field is under the keyboard: it spans ${bounds.top} to ${bounds.bottom}, the keyboard starts at ${height - keyboard}")
    }

    @Test fun landscapeTabletPassword() = runComposeUiTest { keyboardOver(960.dp, 600.dp, 300.dp, "login.password") }
    @Test fun landscapeTabletUsername() = runComposeUiTest { keyboardOver(960.dp, 600.dp, 300.dp, "login.username") }
    @Test fun landscapePhonePassword() = runComposeUiTest { keyboardOver(850.dp, 390.dp, 200.dp, "login.password") }
    @Test fun landscapePhoneUsername() = runComposeUiTest { keyboardOver(850.dp, 390.dp, 200.dp, "login.username") }
}

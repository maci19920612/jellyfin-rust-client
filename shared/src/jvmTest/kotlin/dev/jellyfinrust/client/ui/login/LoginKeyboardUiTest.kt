package dev.jellyfinrust.client.ui.login

import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.awaitCancellation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** What the keyboard is asked for when each field takes focus, not just the constants. */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class LoginKeyboardUiTest {
    private var captured: ImeOptions? = null

    private fun ComposeUiTest.show() = setContent {
        InterceptPlatformTextInput({ request, _ -> captured = request.imeOptions; awaitCancellation() }) {
            JellyfinTheme { LoginContent(LoginForm(), LoginState(), {}) }
        }
    }

    private fun focused(tag: String): ImeOptions {
        return assertNotNull(captured, "no keyboard was requested for $tag")
    }

    @Test
    fun theUsernameFieldAsksForAnEmailKeyboardWithoutCorrectionOrCapitals() = runComposeUiTest {
        show()
        onNodeWithTag("login.username").performClick()
        waitForIdle()
        val options = focused("login.username")
        assertEquals(KeyboardType.Email, options.keyboardType)
        assertEquals(false, options.autoCorrect)
        assertEquals(KeyboardCapitalization.None, options.capitalization)
    }

    @Test
    fun theServerFieldAsksForAUriKeyboardWithoutCorrectionOrCapitals() = runComposeUiTest {
        show()
        onNodeWithTag("login.server").performClick()
        waitForIdle()
        val options = focused("login.server")
        assertEquals(KeyboardType.Uri, options.keyboardType)
        assertEquals(false, options.autoCorrect)
        assertEquals(KeyboardCapitalization.None, options.capitalization)
    }
}

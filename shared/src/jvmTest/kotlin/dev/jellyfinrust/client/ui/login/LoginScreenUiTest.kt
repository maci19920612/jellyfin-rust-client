package dev.jellyfinrust.client.ui.login

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class LoginScreenUiTest {
    @Test
    fun showsError() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(LoginState(error = "Wrong username or password."), {}, {}, {}, {}) } }
        onNodeWithTag("login.error").assertTextEquals("Wrong username or password.")
    }

    @Test
    fun warnsAboutPlainHttpToInternetHost() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(LoginState(server = "http://media.example.com"), {}, {}, {}, {}) } }
        onNodeWithTag("login.insecure").assertExists()
    }

    @Test
    fun noWarningForLocalServer() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(LoginState(server = "192.168.1.5:8096"), {}, {}, {}, {}) } }
        onNodeWithTag("login.insecure").assertDoesNotExist()
    }

    @Test
    fun submitDisabledWhileBusy() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(LoginState(busy = true), {}, {}, {}, {}) } }
        onNodeWithTag("login.submit").assertIsNotEnabled()
    }

    @Test
    fun typingCallsBack() = runComposeUiTest {
        var server = ""
        setContent { JellyfinTheme { LoginContent(LoginState(), { server = it }, {}, {}, {}) } }
        onNodeWithTag("login.server").performTextInput("h:8096")
        assertEquals("h:8096", server)
    }

    @Test
    fun typingPasswordCallsBack() = runComposeUiTest {
        var password = ""
        setContent { JellyfinTheme { LoginContent(LoginState(), {}, {}, { password = it }, {}) } }
        onNodeWithTag("login.password").performTextInput("secret")
        waitForIdle()
        assertEquals("secret", password)
    }

    @Test
    fun tabMovesToNextField() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(LoginState(), {}, {}, {}, {}) } }
        onNodeWithTag("login.server").performClick()
        onNodeWithTag("login.server").performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("login.username").assertIsFocused()
        onNodeWithTag("login.username").performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("login.password").assertIsFocused()
    }

    @Test
    fun enterRightAfterTypingSubmitsTypedPassword() = runComposeUiTest {
        var password = ""
        var submittedWith: String? = null
        setContent { JellyfinTheme { LoginContent(LoginState(), {}, {}, { password = it }, { submittedWith = password }) } }
        onNodeWithTag("login.password").performClick()
        onNodeWithTag("login.password").performTextInput("secret")
        onNodeWithTag("login.password").performKeyInput { pressKey(Key.Enter) }
        assertEquals("secret", submittedWith)
    }

    @Test
    fun enterInPasswordSubmits() = runComposeUiTest {
        var submitted = 0
        setContent { JellyfinTheme { LoginContent(LoginState(password = "pw"), {}, {}, {}, { submitted++ }) } }
        onNodeWithTag("login.password").performClick()
        onNodeWithTag("login.password").performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, submitted)
    }
}

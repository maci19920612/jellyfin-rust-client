package dev.jellyfinrust.client.ui.login

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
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
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LoginScreenUiTest {
    private fun form(server: String = "") = LoginForm().apply { this.server.setTextAndPlaceCursorAtEnd(server) }

    @Test
    fun showsError() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(error = "Wrong username or password."), {}, {}) } }
        onNodeWithTag("login.error").assertTextEquals("Wrong username or password.")
    }

    @Test
    fun warnsAboutPlainHttpToInternetHost() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form("http://media.example.com"), LoginState(), {}, {}) } }
        onNodeWithTag("login.insecure").assertExists()
    }

    @Test
    fun warningFollowsTheTypedAddress() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}, {}) } }
        onNodeWithTag("login.insecure").assertDoesNotExist()
        onNodeWithTag("login.server").performTextInput("http://media.example.com")
        waitForIdle()
        onNodeWithTag("login.insecure").assertExists()
    }

    @Test
    fun noWarningForLocalServer() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form("192.168.1.5:8096"), LoginState(), {}, {}) } }
        onNodeWithTag("login.insecure").assertDoesNotExist()
    }

    @Test
    fun submitDisabledWhileBusy() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(busy = true), {}, {}) } }
        onNodeWithTag("login.submit").assertIsNotEnabled()
    }

    @Test
    fun typingGoesStraightIntoTheForm() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}, {}) } }
        onNodeWithTag("login.server").performTextInput("h:8096")
        onNodeWithTag("login.username").performTextInput("admin")
        onNodeWithTag("login.password").performTextInput("secret")
        assertEquals("h:8096", f.server.text.toString())
        assertEquals("admin", f.username.text.toString())
        assertEquals("secret", f.password.text.toString())
    }

    @Test
    fun editingReportsAnEdit() = runComposeUiTest {
        var edits = 0
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(error = "x"), { edits++ }, {}) } }
        onNodeWithTag("login.username").performTextInput("a")
        waitForIdle()
        assertTrue(edits >= 1)
    }

    @Test
    fun tabMovesToNextField() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}, {}) } }
        onNodeWithTag("login.server").performClick()
        onNodeWithTag("login.server").performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("login.username").assertIsFocused()
        onNodeWithTag("login.username").performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("login.password").assertIsFocused()
    }

    @Test
    fun enterRightAfterTypingSubmitsTypedPassword() = runComposeUiTest {
        val f = form()
        var submittedWith: String? = null
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}, { submittedWith = f.password.text.toString() }) } }
        onNodeWithTag("login.password").performClick()
        onNodeWithTag("login.password").performTextInput("secret")
        onNodeWithTag("login.password").performKeyInput { pressKey(Key.Enter) }
        assertEquals("secret", submittedWith)
    }

    @Test
    fun enterInServerAndUsernameMovesOnAndEnterInPasswordSubmits() = runComposeUiTest {
        var submitted = 0
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}, { submitted++ }) } }
        onNodeWithTag("login.server").performClick()
        onNodeWithTag("login.server").performKeyInput { pressKey(Key.Enter) }
        onNodeWithTag("login.username").assertIsFocused()
        onNodeWithTag("login.username").performKeyInput { pressKey(Key.Enter) }
        onNodeWithTag("login.password").assertIsFocused()
        assertEquals(0, submitted)
        onNodeWithTag("login.password").performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, submitted)
    }

    @Test
    fun formScrollsWhenTheKeyboardLeavesLittleRoom() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { Box(Modifier.height(220.dp)) { LoginContent(f, LoginState(), {}, {}) } } }
        onNodeWithTag("login.submit").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun keyboardNextMovesFromServerToUsername() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}, {}) } }
        onNodeWithTag("login.server").performClick()
        onNodeWithTag("login.server").performImeAction()
        onNodeWithTag("login.username").assertIsFocused()
    }

    @Test
    fun formFitsANarrowPhone() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { Box(Modifier.width(300.dp)) { LoginContent(f, LoginState(), {}, {}) } } }
        onNodeWithTag("login.submit").assertWidthIsEqualTo(268.dp).assertLeftPositionInRootIsEqualTo(16.dp)
    }
}

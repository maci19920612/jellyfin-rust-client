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
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers

@OptIn(ExperimentalTestApi::class)
class LoginScreenUiTest {
    private fun form(server: String = "") = LoginForm().apply { this.server.setTextAndPlaceCursorAtEnd(server) }

    @Test
    fun showsError() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(error = "Wrong username or password."), {}) } }
        onNodeWithTag("login.error").assertTextEquals("Wrong username or password.")
    }

    @Test
    fun warnsAboutPlainHttpToInternetHost() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form("http://media.example.com"), LoginState(), {}) } }
        onNodeWithTag("login.insecure").assertExists()
    }

    @Test
    fun warningFollowsTheTypedAddress() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}) } }
        onNodeWithTag("login.insecure").assertDoesNotExist()
        onNodeWithTag("login.server").performTextInput("http://media.example.com")
        waitForIdle()
        onNodeWithTag("login.insecure").assertExists()
    }

    @Test
    fun noWarningForLocalServer() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form("192.168.1.5:8096"), LoginState(), {}) } }
        onNodeWithTag("login.insecure").assertDoesNotExist()
    }

    @Test
    fun submitDisabledWhileBusy() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(busy = true), {}) } }
        onNodeWithTag("login.submit").assertIsNotEnabled()
    }

    @Test
    fun typingGoesStraightIntoTheForm() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}) } }
        onNodeWithTag("login.server").performTextInput("h:8096")
        onNodeWithTag("login.username").performTextInput("admin")
        onNodeWithTag("login.password").performTextInput("secret")
        assertEquals("h:8096", f.server.text.toString())
        assertEquals("admin", f.username.text.toString())
        assertEquals("secret", f.password.text.toString())
    }


    @Test
    fun tabMovesToNextField() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}) } }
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
        setContent { JellyfinTheme { LoginContent(f, LoginState(), { submittedWith = f.password.text.toString() }) } }
        onNodeWithTag("login.password").performClick()
        onNodeWithTag("login.password").performTextInput("secret")
        onNodeWithTag("login.password").performKeyInput { pressKey(Key.Enter) }
        assertEquals("secret", submittedWith)
    }

    @Test
    fun enterInServerAndUsernameMovesOnAndEnterInPasswordSubmits() = runComposeUiTest {
        var submitted = 0
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), { submitted++ }) } }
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
        setContent { JellyfinTheme { Box(Modifier.height(220.dp)) { LoginContent(f, LoginState(), {}) } } }
        onNodeWithTag("login.submit").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun keyboardNextMovesFromServerToUsername() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}) } }
        onNodeWithTag("login.server").performClick()
        onNodeWithTag("login.server").performImeAction()
        onNodeWithTag("login.username").assertIsFocused()
    }

    @Test
    fun formFitsANarrowPhone() = runComposeUiTest {
        val f = form()
        setContent { JellyfinTheme { Box(Modifier.width(300.dp)) { LoginContent(f, LoginState(), {}) } } }
        onNodeWithTag("login.card").assertWidthIsEqualTo(268.dp).assertLeftPositionInRootIsEqualTo(16.dp)
        onNodeWithTag("login.submit").assertWidthIsEqualTo(212.dp).assertLeftPositionInRootIsEqualTo(44.dp)
    }

    @Test
    fun signInIsTheWebClientsCard() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(), {}) } }
        onNodeWithTag("login.card").assertIsDisplayed()
        onNodeWithText("Jellyfin Rust").assertIsDisplayed()
        onNodeWithText("Please Sign In").assertIsDisplayed()
        onNodeWithTag("login.submit").assertTextEquals("Sign In")
        // The card is at most 400dp wide, like the web's.
        val width = onNodeWithTag("login.card").fetchSemanticsNode().let { it.size.width / it.layoutInfo.density.density }
        assertTrue(width <= 400f, "card is $width dp wide")
    }

    @Test
    fun fieldsAreNamedByTheLabelsAboveThem() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(), {}) } }
        for ((tag, label) in listOf("login.server" to "Server", "login.username" to "Username", "login.password" to "Password")) {
            onNodeWithTag(tag).assertContentDescriptionContains(label)
            val labelTop = onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
            assertTrue(labelTop < onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top, "$label sits above its field")
        }
    }

    @Test
    fun allFieldsAreTheSameHeightWithOrWithoutAPlaceholder() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(), {}) } }
        val heights = listOf("login.server", "login.username", "login.password").map { onNodeWithTag(it).fetchSemanticsNode().size.height }
        assertEquals(1, heights.distinct().size, "field heights $heights")
    }

    @Test
    fun errorShowsInABannerAboveTheFields() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(error = "Wrong username or password."), {}) } }
        val error = onNodeWithTag("login.error").fetchSemanticsNode().boundsInRoot
        val server = onNodeWithTag("login.server").fetchSemanticsNode().boundsInRoot
        assertTrue(error.bottom <= server.top, "the error banner comes before the fields")
    }

    @Test
    fun theErrorStaysWhileTheUserCorrectsTheForm() = runComposeUiTest {
        // As on the web: the message stays until the next attempt, so nothing moves while typing.
        val model = LoginModel({ _, _, _ -> error("not called") }, Dispatchers.Unconfined)
        setContent { JellyfinTheme { LoginScreen(model) } }
        onNodeWithTag("login.submit").performClick()
        waitForIdle()
        onNodeWithTag("login.error").assertTextEquals("Enter your username.")
        val passwordTop = onNodeWithTag("login.password").fetchSemanticsNode().boundsInRoot.top
        onNodeWithTag("login.username").performTextInput("adm")
        waitForIdle()
        onNodeWithTag("login.error").assertExists()
        assertEquals(passwordTop, onNodeWithTag("login.password").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun aNewErrorScrollsIntoView() = runComposeUiTest {
        // A phone with the keyboard up: the user is at the bottom of the card when the error arrives.
        var state by mutableStateOf(LoginState())
        setContent { JellyfinTheme { Box(Modifier.height(220.dp)) { LoginContent(form(), state, {}) } } }
        onNodeWithTag("login.submit").performScrollTo()
        state = LoginState(error = "Wrong username or password.")
        waitForIdle()
        onNodeWithTag("login.error").assertIsDisplayed()
        // The same message again after another attempt is brought back into view too.
        onNodeWithTag("login.submit").performScrollTo()
        state = LoginState(busy = true, error = "Wrong username or password.")
        waitForIdle()
        state = LoginState(error = "Wrong username or password.")
        waitForIdle()
        onNodeWithTag("login.error").assertIsDisplayed()
    }

    @Test
    fun theErrorIsAnnouncedToScreenReaders() = runComposeUiTest {
        setContent { JellyfinTheme { LoginContent(form(), LoginState(error = "Wrong username or password."), {}) } }
        onNodeWithTag("login.error").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun fieldsKeepOneHeightOnANarrowPhoneWithLargeText() = runComposeUiTest {
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.3f)) {
                JellyfinTheme { Box(Modifier.width(300.dp)) { LoginContent(form(), LoginState(), {}) } }
            }
        }
        val heights = listOf("login.server", "login.username", "login.password").map { onNodeWithTag(it).fetchSemanticsNode().size.height }
        assertEquals(1, heights.distinct().size, "field heights $heights")
    }
}

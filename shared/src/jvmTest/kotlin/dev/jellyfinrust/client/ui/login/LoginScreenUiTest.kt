package dev.jellyfinrust.client.ui.login

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.foundation.focusable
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
import dev.jellyfinrust.client.data.SignInError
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
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.assertTextContains
import kotlin.test.assertNotEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText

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
    fun fieldsReadTheirLabelAndWhatWasTyped() = runComposeUiTest {
        val f = form("http://h:8096").apply { username.setTextAndPlaceCursorAtEnd("admin") }
        setContent { JellyfinTheme { LoginContent(f, LoginState(), {}) } }
        val typed = mapOf("login.server" to "http://h:8096", "login.username" to "admin")
        for ((tag, label) in listOf("login.server" to "Server", "login.username" to "Username", "login.password" to "Password")) {
            // A content description on an edit box can be read instead of what was typed (TalkBack).
            onNodeWithTag(tag).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
                .assertTextContains(label)
            typed[tag]?.let { onNodeWithTag(tag).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(it))) }
            // The label is drawn above the input box, which is the field's lower 41dp.
            val labelBottom = onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom
            val field = onNodeWithTag(tag).fetchSemanticsNode()
            assertTrue(field.boundsInRoot.bottom - labelBottom >= 40f * field.layoutInfo.density.density, "$label sits above its box")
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
        state = LoginState(error = "Wrong username or password.", attempt = 1)
        waitForIdle()
        onNodeWithTag("login.error").assertIsDisplayed()
    }

    @Test
    fun theErrorIsAnnouncedToScreenReaders() = runComposeUiTest {
        // The region is always there, so a message appearing inside it is a change of the region itself.
        var state by mutableStateOf(LoginState())
        setContent { JellyfinTheme { LoginContent(form(), state, {}) } }
        val region = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        onNodeWithTag("login.errorRegion").assert(region)
        state = LoginState(error = "Wrong username or password.", attempt = 1)
        onNodeWithTag("login.errorRegion").assert(region).assert(hasAnyDescendant(hasText("Wrong username or password.")))
    }

    private val region = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val merging = SemanticsMatcher("merges its descendants") { it.config.isMergingSemanticsOfDescendants }

    @Test
    fun whereOnlyALabelIsAnnouncedTheMessageIsTheRegionsOwn() = runComposeUiTest {
        // As on iOS.
        var state by mutableStateOf(LoginState())
        setContent { JellyfinTheme { LoginErrorRegion(state, Modifier.focusable(), speaksItsLabel = true) } }
        // Empty, it is no stop for the reader.
        onNodeWithTag("login.errorRegion").assert(region).assert(!merging).assertHeightIsEqualTo(0.dp)
        state = LoginState(error = "Wrong username or password.", attempt = 1)
        onNodeWithTag("login.errorRegion").assert(region).assert(merging).assert(hasText("Wrong username or password."))
        // Nothing in it is a stop of its own, which would take the text out of the region's label.
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun whereOnlyALabelIsAnnouncedARepeatedFailureIsANewRegion() = runComposeUiTest {
        val message = "Wrong username or password."
        var state by mutableStateOf(LoginState(error = message, attempt = 1))
        setContent { JellyfinTheme { LoginErrorRegion(state, Modifier, speaksItsLabel = true) } }
        fun id() = onNodeWithTag("login.errorRegion").assert(hasText(message)).fetchSemanticsNode().id
        val first = id()
        state = LoginState(busy = true, error = message, attempt = 1)
        assertEquals(first, id(), "not announced again while the next attempt runs")
        state = LoginState(error = message, attempt = 2)
        val second = id()
        assertNotEquals(first, second)
        // At once after the last one, without an attempt running in between, as with an empty username.
        state = LoginState(error = message, attempt = 3)
        assertNotEquals(second, id())
    }

    @Test
    fun elsewhereTheRegionStaysAndDoesNotMerge() = runComposeUiTest {
        // As TalkBack needs it: the one region, with the message changing inside it.
        val message = "Wrong username or password."
        var state by mutableStateOf(LoginState(error = message, attempt = 1))
        setContent { JellyfinTheme { LoginErrorRegion(state, Modifier, speaksItsLabel = false) } }
        fun id() = onNodeWithTag("login.errorRegion").assert(region).assert(!merging).fetchSemanticsNode().id
        val first = id()
        state = LoginState(error = message, attempt = 2)
        assertEquals(first, id())
    }

    @Test
    fun aRepeatedFailureIsANewMessage() = runComposeUiTest {
        // The same words after another attempt replace the message, so the region changes and speaks again.
        var state by mutableStateOf(LoginState(error = "Wrong username or password.", attempt = 1))
        setContent { JellyfinTheme { LoginContent(form(), state, {}) } }
        val first = onNodeWithTag("login.error").fetchSemanticsNode().id
        state = LoginState(busy = true, error = "Wrong username or password.", attempt = 1)
        waitForIdle()
        assertEquals(first, onNodeWithTag("login.error").fetchSemanticsNode().id, "kept while the attempt runs")
        state = LoginState(error = "Wrong username or password.", attempt = 2)
        waitForIdle()
        assertNotEquals(first, onNodeWithTag("login.error").fetchSemanticsNode().id)
    }

    @Test
    fun pressingSignInAgainWithTheUsernameStillBlankBringsTheErrorBack() = runComposeUiTest {
        val model = LoginModel({ _, _, _ -> error("not called") }, Dispatchers.Unconfined)
        setContent { JellyfinTheme { Box(Modifier.height(220.dp)) { LoginScreen(model) } } }
        onNodeWithTag("login.submit").performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag("login.error").assertIsDisplayed()
        onNodeWithTag("login.submit").performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag("login.error").assertIsDisplayed()
    }

    @Test
    fun signInKeepsItsWholeLabelWithLargeText() = runComposeUiTest {
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                JellyfinTheme { LoginContent(form(), LoginState(), {}) }
            }
        }
        val label = onNodeWithText("Sign In", useUnmergedTree = true).fetchSemanticsNode()
        val labelDp = label.size.height / label.layoutInfo.density.density
        // 14sp at twice the size needs about 33dp; the old fixed 40dp button left 20.
        assertTrue(labelDp >= 30f, "label is $labelDp dp tall")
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

    @Test
    fun aFailedAttemptTakesFocusToTheFieldToFix() = runComposeUiTest {
        // Desktop screen readers ignore live regions; they do read the field focus moves to.
        var state by mutableStateOf(LoginState())
        setContent { JellyfinTheme { LoginContent(form(), state, {}) } }
        onNodeWithTag("login.username").performClick()
        state = LoginState(error = "Wrong username or password.", errorField = LoginField.Password, attempt = 1)
        waitForIdle()
        onNodeWithTag("login.password").assertIsFocused()
        onNodeWithTag("login.server").performClick()
        state = LoginState(error = "Enter your username.", errorField = LoginField.Username, attempt = 2)
        waitForIdle()
        onNodeWithTag("login.username").assertIsFocused()
    }

    @Test
    fun theFieldToFixCarriesTheMessageOnceTheAttemptEnds() = runComposeUiTest {
        val message = "Wrong username or password."
        var state by mutableStateOf(LoginState(error = message, errorField = LoginField.Password, attempt = 1))
        setContent { JellyfinTheme { LoginContent(form(), state, {}) } }
        onNodeWithTag("login.password").assertTextContains(message)
        onNodeWithTag("login.username").assert(!hasText(message))
        // Left out while the next attempt runs, so the message coming back is a change a screen reader hears.
        state = state.copy(busy = true)
        waitForIdle()
        onNodeWithTag("login.password").assert(!hasText(message))
        state = state.copy(busy = false, attempt = 2)
        waitForIdle()
        onNodeWithTag("login.password").assertTextContains(message)
    }

    @Test
    fun aFailureOnTheFieldThatHasFocusMovesFocusAwayAndBack() = runComposeUiTest {
        // Enter in the password field, wrong password: focus is already there, so on desktop focus
        // steps to the message and back, which a screen reader hears as two changes.
        var state by mutableStateOf(LoginState())
        setContent { JellyfinTheme { LoginContent(form(), state, {}) } }
        onNodeWithTag("login.password").performClick()
        onNodeWithTag("login.password").assertIsFocused()
        mainClock.autoAdvance = false
        state = LoginState(error = "Wrong username or password.", errorField = LoginField.Password, attempt = 1)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        onNodeWithTag("login.banner").assertIsFocused()
        mainClock.advanceTimeBy(500)
        onNodeWithTag("login.password").assertIsFocused()
    }

    private fun ComposeUiTest.failWhileTheFieldHasFocus(f: LoginForm, field: LoginField, tag: String): (LoginState) -> Unit {
        var state by mutableStateOf(LoginState())
        setContent { JellyfinTheme { LoginContent(f, state, {}) } }
        onNodeWithTag(tag).performClick()
        mainClock.autoAdvance = false
        state = LoginState(error = "Wrong username or password.", errorField = field, attempt = 1)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        onNodeWithTag("login.banner").assertIsFocused()
        return { state = it }
    }

    @Test
    fun aClickDuringTheStepIsNotUndone() = runComposeUiTest {
        failWhileTheFieldHasFocus(form(), LoginField.Password, "login.password")
        onNodeWithTag("login.username").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithTag("login.username").assertIsFocused()
    }

    @Test
    fun aKeyDuringTheStepGoesBackToTheField() = runComposeUiTest {
        val f = form().apply { password.setTextAndPlaceCursorAtEnd("secrex") }
        failWhileTheFieldHasFocus(f, LoginField.Password, "login.password")
        onNodeWithTag("login.banner").performKeyInput { pressKey(Key.Backspace) }
        mainClock.advanceTimeByFrame()
        onNodeWithTag("login.password").assertIsFocused()
        assertEquals("secre", f.password.text.toString())
    }

    @Test
    fun theStepIsOverWithinAFewFrames() = runComposeUiTest {
        failWhileTheFieldHasFocus(form(), LoginField.Password, "login.password")
        mainClock.advanceTimeBy(100)
        onNodeWithTag("login.password").assertIsFocused()
    }

    @Test
    fun theMessageIsNoTabStop() = runComposeUiTest {
        setContent {
            JellyfinTheme { LoginContent(form(), LoginState(error = "Can't reach the server.", errorField = LoginField.Server, attempt = 1), {}) }
        }
        onNodeWithTag("login.server").assertIsFocused()
        onNodeWithTag("login.server").performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.Tab); keyUp(Key.ShiftLeft) }
        onNodeWithTag("login.banner").assertIsNotFocused()
    }

    @Test
    fun backspaceDuringTheStepDeletesBeforeTheCursor() = runComposeUiTest {
        val f = form("http://hoxst:8096")
        var state by mutableStateOf(LoginState())
        setContent { JellyfinTheme { LoginContent(f, state, {}) } }
        onNodeWithTag("login.server").performClick()
        f.server.edit { placeCursorBeforeCharAt(10) } // just after the stray "x"
        mainClock.autoAdvance = false
        state = LoginState(error = "Can't reach the server.", errorField = LoginField.Server, attempt = 1)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        onNodeWithTag("login.banner").assertIsFocused().performKeyInput { pressKey(Key.Backspace) }
        mainClock.advanceTimeByFrame()
        assertEquals("http://host:8096", f.server.text.toString())
    }

    @Test
    fun aScreenBuiltAgainLeavesFocusAloneForAnAttemptAlreadyShown() = runComposeUiTest {
        // The model outlives the screen: Android rebuilds the Activity on a font-size change.
        val model = LoginModel({ _, _, _ -> throw SignInError.ServerUnreachable() }, Dispatchers.Unconfined)
        var shown by mutableStateOf(true)
        setContent { JellyfinTheme { if (shown) LoginScreen(model) } }
        onNodeWithTag("login.username").performTextInput("admin")
        onNodeWithTag("login.submit").performClick()
        waitForIdle()
        onNodeWithTag("login.server").assertIsFocused()
        shown = false
        waitForIdle()
        shown = true
        waitForIdle()
        onNodeWithTag("login.server").assertIsNotFocused()
        onNodeWithTag("login.error").assertExists()
    }
}

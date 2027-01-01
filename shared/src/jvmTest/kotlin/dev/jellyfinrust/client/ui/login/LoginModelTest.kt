package dev.jellyfinrust.client.ui.login

import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.SignIn
import dev.jellyfinrust.client.data.SignInError
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LoginModelTest {
    private val session = Session("http://h", "s", "u", "admin", "t")

    private fun TestScope.model(signIn: SignIn) = LoginModel(signIn, StandardTestDispatcher(testScheduler)).apply {
        form.server.setTextAndPlaceCursorAtEnd("http://h")
        form.username.setTextAndPlaceCursorAtEnd("admin")
        form.password.setTextAndPlaceCursorAtEnd("pw")
    }

    @Test
    fun blankUsernameShowsError() = runTest {
        var called = false
        val m = model { _, _, _ -> called = true; session }
        m.form.username.setTextAndPlaceCursorAtEnd("  ")
        m.submit()
        runCurrent()
        assertEquals("Enter your username.", m.state.value.error)
        assertFalse(called)
    }

    @Test
    fun passesFieldsAndClearsBusyOnSuccess() = runTest {
        var args: List<String>? = null
        val m = model { s, u, p -> args = listOf(s, u, p); session }
        m.submit()
        runCurrent()
        assertEquals(listOf("http://h", "admin", "pw"), args)
        assertFalse(m.state.value.busy)
        assertNull(m.state.value.error)
    }

    @Test
    fun busyWhileSigningIn() = runTest {
        val gate = CompletableDeferred<Session>()
        val m = model { _, _, _ -> gate.await() }
        m.submit()
        runCurrent()
        assertTrue(m.state.value.busy)
        m.submit() // ignored while busy
        gate.complete(session)
        runCurrent()
        assertFalse(m.state.value.busy)
    }

    @Test
    fun errorsAreShownWithTheirCopy() = runTest {
        val cases = listOf(
            SignInError.InvalidCredentials() to "Wrong username or password.",
            SignInError.ServerUnreachable() to "Can't reach the server. Check the address.",
            SignInError.NotAServer() to "That address isn't a Jellyfin server.",
            SignInError.Other("Enter a server address") to "Enter a server address",
        )
        for ((error, copy) in cases) {
            val m = model { _, _, _ -> throw error }
            m.submit()
            runCurrent()
            assertEquals(copy, m.state.value.error)
            assertFalse(m.state.value.busy)
        }
    }


    @Test
    fun theLastErrorStaysUntilTheNextAttemptEnds() = runTest {
        var gate = CompletableDeferred<Session>()
        val m = model { _, _, _ -> gate.await() }
        gate.completeExceptionally(SignInError.InvalidCredentials())
        m.submit()
        runCurrent()
        assertEquals("Wrong username or password.", m.state.value.error)
        gate = CompletableDeferred()
        m.submit()
        runCurrent()
        assertTrue(m.state.value.busy)
        assertEquals("Wrong username or password.", m.state.value.error, "kept while the new attempt runs")
        gate.complete(session)
        runCurrent()
        assertNull(m.state.value.error)
    }

    @Test
    fun everyAttemptThatEndsIsCounted() = runTest {
        // Even a repeat of the same message is a new state, so the screen shows and announces it again.
        val m = model { _, _, _ -> throw SignInError.InvalidCredentials() }
        m.form.username.setTextAndPlaceCursorAtEnd("")
        m.submit()
        m.submit()
        runCurrent()
        assertEquals(2, m.state.value.attempt)
        m.form.username.setTextAndPlaceCursorAtEnd("admin")
        m.submit()
        runCurrent()
        assertEquals(3, m.state.value.attempt)
        assertEquals("Wrong username or password.", m.state.value.error)
    }

    @Test
    fun eachErrorNamesTheFieldToFix() = runTest {
        val cases = listOf(
            SignInError.InvalidCredentials() to LoginField.Password,
            SignInError.Refused(403) to LoginField.Username,
            SignInError.ServerUnreachable() to LoginField.Server,
            SignInError.NotAServer() to LoginField.Server,
            SignInError.Other("Enter a server address") to LoginField.Server,
        )
        for ((error, field) in cases) {
            val m = model { _, _, _ -> throw error }
            m.submit()
            runCurrent()
            assertEquals(field, m.state.value.errorField, "$error")
        }
        val blank = model { _, _, _ -> session }
        blank.form.username.setTextAndPlaceCursorAtEnd("")
        blank.submit()
        assertEquals(LoginField.Username, blank.state.value.errorField)
        val ok = model { _, _, _ -> session }
        ok.submit()
        runCurrent()
        assertNull(ok.state.value.errorField)
    }

    @Test
    fun focusForALaterAttemptIsNotUndoneByAnEarlierOne() = runTest {
        // Attempt 2 can end before the screen reports attempt 1's focus move: 2 must stay pending.
        val m = model { _, _, _ -> error("not called") }
        m.submit()
        m.submit()
        m.focusMoved(2)
        m.focusMoved(1)
        assertEquals(2, m.state.value.focusedAttempt)
    }

    @Test
    fun localNetworkDeniedMarksStateAndClearsOnNextAttempt() = runTest {
        var failWithDenied = true
        val m = model { _, _, _ ->
            if (failWithDenied) throw SignInError.LocalNetworkDenied(permanentlyDenied = true)
            session
        }
        m.submit()
        runCurrent()
        assertTrue(m.state.value.localNetworkDenied)
        assertEquals(LoginField.Server, m.state.value.errorField)
        assertTrue(m.state.value.error!!.contains("local network"))

        failWithDenied = false
        m.submit()
        runCurrent()
        assertFalse(m.state.value.localNetworkDenied)
        assertNull(m.state.value.error)
    }
}

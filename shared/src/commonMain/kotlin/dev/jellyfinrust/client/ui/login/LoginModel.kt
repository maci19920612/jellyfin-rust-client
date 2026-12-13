package dev.jellyfinrust.client.ui.login

import androidx.compose.foundation.text.input.TextFieldState
import dev.jellyfinrust.client.data.SignIn
import dev.jellyfinrust.client.data.SignInError
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

/**
 * The form's text. The text fields edit it in place, so there is no copy that could lag behind
 * fast typing, and submit always reads what is on screen.
 */
class LoginForm {
    val server = TextFieldState()
    val username = TextFieldState()
    val password = TextFieldState()
}

data class LoginState(
    val busy: Boolean = false,
    val error: String? = null,
    /** How many attempts have ended, failed checks included: each one is shown and announced afresh. */
    val attempt: Int = 0,
)

/** The sign-in form. On success the session changes and the app leaves this screen by itself. */
class LoginModel(
    private val signIn: SignIn,
    context: CoroutineContext = Dispatchers.Main,
) : ScreenModel(context) {
    val form = LoginForm()
    private val current = MutableStateFlow(LoginState())
    val state: StateFlow<LoginState> = current.asStateFlow()

    fun submit() {
        if (current.value.busy) return
        val server = form.server.text.toString()
        val username = form.username.text.toString()
        val password = form.password.text.toString()
        if (username.isBlank()) {
            current.update { it.copy(error = "Enter your username.", attempt = it.attempt + 1) }
            return
        }
        // The last message stays until this attempt ends, as on the web, so the form doesn't jump.
        current.update { it.copy(busy = true) }
        scope.launch {
            val error = try {
                signIn.signIn(server, username.trim(), password)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInError) {
                e.message
            } catch (e: Exception) {
                "Sign-in failed: ${e.message}"
            }
            current.update { it.copy(busy = false, error = error, attempt = it.attempt + 1) }
        }
    }
}

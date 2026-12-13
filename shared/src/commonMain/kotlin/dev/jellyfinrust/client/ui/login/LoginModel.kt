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

/** The field a failed attempt asks the user to fix. */
enum class LoginField { Server, Username, Password }

data class LoginState(
    val busy: Boolean = false,
    val error: String? = null,
    /** How many attempts have ended, failed checks included: each one is shown and announced afresh. */
    val attempt: Int = 0,
    val errorField: LoginField? = null,
    /**
     * The last attempt whose field has taken focus. The model outlives the screen, so a screen
     * built again (Android recreates its Activity) must not move focus for an attempt already shown.
     */
    val focusedAttempt: Int = 0,
)

/** The sign-in form. On success the session changes and the app leaves this screen by itself. */
class LoginModel(
    private val signIn: SignIn,
    context: CoroutineContext = Dispatchers.Main,
) : ScreenModel(context) {
    val form = LoginForm()
    private val current = MutableStateFlow(LoginState())
    val state: StateFlow<LoginState> = current.asStateFlow()

    /** The screen moved focus to the field [attempt] asks to fix. */
    fun focusMoved(attempt: Int) {
        current.update { it.copy(focusedAttempt = maxOf(it.focusedAttempt, attempt)) }
    }

    fun submit() {
        if (current.value.busy) return
        val server = form.server.text.toString()
        val username = form.username.text.toString()
        val password = form.password.text.toString()
        if (username.isBlank()) {
            current.update { it.copy(error = "Enter your username.", errorField = LoginField.Username, attempt = it.attempt + 1) }
            return
        }
        // The last message stays until this attempt ends, as on the web, so the form doesn't jump.
        current.update { it.copy(busy = true) }
        scope.launch {
            val (error, field) = try {
                signIn.signIn(server, username.trim(), password)
                null to null
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInError.InvalidCredentials) {
                e.message to LoginField.Password
            } catch (e: SignInError.Refused) {
                // The address works; the account was turned down (disabled, no remote access).
                e.message to LoginField.Username
            } catch (e: SignInError) {
                // Unreachable, not a server, no address, or a suggested address: all about the server.
                e.message to LoginField.Server
            } catch (e: Exception) {
                "Sign-in failed: ${e.message}" to LoginField.Server
            }
            current.update { it.copy(busy = false, error = error, errorField = field, attempt = it.attempt + 1) }
        }
    }
}

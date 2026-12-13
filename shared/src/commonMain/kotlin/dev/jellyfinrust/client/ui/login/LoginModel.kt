package dev.jellyfinrust.client.ui.login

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

data class LoginState(
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val error: String? = null,
)

/** The sign-in form. On success the session changes and the app leaves this screen by itself. */
class LoginModel(
    private val signIn: SignIn,
    context: CoroutineContext = Dispatchers.Main,
) : ScreenModel(context) {
    private val current = MutableStateFlow(LoginState())
    val state: StateFlow<LoginState> = current.asStateFlow()

    fun onServer(value: String) = current.update { it.copy(server = value, error = null) }
    fun onUsername(value: String) = current.update { it.copy(username = value, error = null) }
    fun onPassword(value: String) = current.update { it.copy(password = value, error = null) }

    fun submit() {
        val form = current.value
        if (form.busy) return
        if (form.username.isBlank()) {
            current.update { it.copy(error = "Enter your username.") }
            return
        }
        current.update { it.copy(busy = true, error = null) }
        scope.launch {
            val error = try {
                signIn.signIn(form.server, form.username.trim(), form.password)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInError) {
                e.message
            } catch (e: Exception) {
                "Sign-in failed: ${e.message}"
            }
            current.update { it.copy(busy = false, error = error) }
        }
    }
}

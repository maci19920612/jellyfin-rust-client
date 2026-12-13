package dev.jellyfinrust.client.ui.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.drop
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.data.sendsPasswordInClear

@Composable
fun LoginScreen(model: LoginModel) {
    val state by model.state.collectAsState()
    LoginContent(state, model::onServer, model::onUsername, model::onPassword, model::submit)
}

@Composable
fun LoginContent(
    state: LoginState,
    onServer: (String) -> Unit,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val password = rememberTextFieldState(state.password)
    // Hand over the password as typed right now: the mirroring below runs a frame later.
    val submit = {
        onPassword(password.text.toString())
        onSubmit()
    }
    val submitOnEnter = Modifier.onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown && (it.key == Key.Enter || it.key == Key.NumPadEnter)) {
            submit()
            true
        } else {
            false
        }
    }
    Box(Modifier.fillMaxSize().testTag("screen.login"), contentAlignment = Alignment.Center) {
        Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(AppInfo.NAME, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
            Text("Sign in to your server", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = state.server,
                onValueChange = onServer,
                label = { Text("Server") },
                placeholder = { Text("http://192.168.1.10:8096") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("login.server").then(submitOnEnter),
            )
            if (sendsPasswordInClear(state.server)) {
                Text(
                    "This address uses plain http:// over the internet, so your password is sent unencrypted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("login.insecure"),
                )
            }
            OutlinedTextField(
                value = state.username,
                onValueChange = onUsername,
                label = { Text("Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("login.username").then(submitOnEnter),
            )
            LaunchedEffect(password) {
                snapshotFlow { password.text.toString() }.drop(1).collect(onPassword)
            }
            OutlinedSecureTextField(
                state = password,
                label = { Text("Password") },
                onKeyboardAction = { submit() },
                modifier = Modifier.fillMaxWidth().testTag("login.password").then(submitOnEnter),
            )
            if (state.error != null) {
                Text(state.error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("login.error"))
            }
            Button(
                onClick = submit,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().height(44.dp).testTag("login.submit"),
            ) {
                if (state.busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("Sign in")
                }
            }
        }
    }
}

package dev.jellyfinrust.client.ui.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.data.sendsPasswordInClear

@Composable
fun LoginScreen(model: LoginModel) {
    val state by model.state.collectAsState()
    LoginContent(model.form, state, model::clearError, model::submit)
}

@Composable
fun LoginContent(
    form: LoginForm,
    state: LoginState,
    onEdit: () -> Unit,
    onSubmit: () -> Unit,
) {
    LaunchedEffect(form) {
        snapshotFlow { Triple(form.server.text.toString(), form.username.text.toString(), form.password.text.toString()) }
            .drop(1)
            .collect { onEdit() }
    }
    // Enter works like the keyboard's own action: next field, and sign in from the password.
    val focus = LocalFocusManager.current
    fun onEnter(action: () -> Unit) = Modifier.onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown && (it.key == Key.Enter || it.key == Key.NumPadEnter)) {
            action()
            true
        } else {
            false
        }
    }
    val nextOnEnter = onEnter { focus.moveFocus(FocusDirection.Next) }
    val submitOnEnter = onEnter(onSubmit)
    Box(Modifier.fillMaxSize().testTag("screen.login"), contentAlignment = Alignment.Center) {
        // Scrolls when the keyboard leaves too little room; the focused field is brought into view.
        Column(
            Modifier.widthIn(max = 392.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(AppInfo.NAME, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
            Text("Sign in to your server", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                state = form.server,
                label = { Text("Server") },
                placeholder = { Text("http://192.168.1.10:8096") },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().testTag("login.server").then(nextOnEnter),
            )
            if (sendsPasswordInClear(form.server.text.toString())) {
                Text(
                    "This address uses plain http:// over the internet, so your password is sent unencrypted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("login.insecure"),
                )
            }
            OutlinedTextField(
                state = form.username,
                label = { Text("Username") },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().testTag("login.username").then(nextOnEnter),
            )
            OutlinedSecureTextField(
                state = form.password,
                label = { Text("Password") },
                onKeyboardAction = { onSubmit() },
                modifier = Modifier.fillMaxWidth().testTag("login.password").then(submitOnEnter),
            )
            if (state.error != null) {
                Text(state.error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("login.error"))
            }
            Button(
                onClick = onSubmit,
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

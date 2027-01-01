package dev.jellyfinrust.client.ui.login

import dev.jellyfinrust.client.ui.components.contentPadding
import dev.jellyfinrust.client.ui.components.imeInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JfColors
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.text.input.delete
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.data.sendsPasswordInClear

@Composable
fun LoginScreen(model: LoginModel, onOpenSettings: (() -> Unit)? = null) {
    val state by model.state.collectAsState()
    LoginContent(model.form, state, model::submit, model::focusMoved, onOpenSettings)
}

@Composable
fun LoginContent(
    form: LoginForm,
    state: LoginState,
    onSubmit: () -> Unit,
    onFocusMoved: (attempt: Int) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
) {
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
    // After a failed attempt focus goes to the field to fix, which carries the message (below):
    // desktop screen readers ignore live regions but read the field that takes focus.
    val requesters = remember { LoginField.entries.associateWith { FocusRequester() } }
    val bannerRequester = remember { FocusRequester() }
    // The whole focused field is kept above the keyboard, not just its text line.
    val visibility = remember { LoginField.entries.associateWith { BringIntoViewRequester() } }
    var focusedField by remember { mutableStateOf<LoginField?>(null) }
    fun tracksFocus(field: LoginField) = Modifier.bringIntoViewRequester(visibility.getValue(field)).onFocusChanged {
        if (it.isFocused) focusedField = field else if (focusedField == field) focusedField = null
    }
    // Again as the keyboard grows and shrinks the room above it, for as long as a field has focus.
    val keyboard = imeInsets()
    val density = LocalDensity.current
    LaunchedEffect(focusedField) {
        val field = focusedField ?: return@LaunchedEffect
        snapshotFlow { keyboard.getBottom(density) }.collectLatest {
            withFrameNanos { }
            visibility.getValue(field).bringIntoView()
        }
    }
    // The message takes focus only for that step, so it is never a Tab stop.
    var stepping by remember { mutableStateOf(false) }
    var bannerFocused by remember { mutableStateOf(false) }
    LaunchedEffect(state.attempt) {
        val field = state.errorField
        if (state.attempt <= state.focusedAttempt || state.busy || field == null) return@LaunchedEffect
        val target = requesters.getValue(field)
        if (!announceByRefocus || focusedField != field) {
            target.requestFocus()
            onFocusMoved(state.attempt)
            return@LaunchedEffect
        }
        // Already there, so no focus change to hear: step to the message and back. A click or Tab
        // elsewhere meanwhile wins, and a key pressed on the message hands focus straight back.
        try {
            stepping = true
            withFrameNanos { }
            bannerRequester.requestFocus()
            repeat(REFOCUS_FRAMES) { withFrameNanos { } }
            if (bannerFocused) target.requestFocus()
            onFocusMoved(state.attempt)
        } finally {
            stepping = false
        }
    }
    fun textOf(field: LoginField) = when (field) {
        LoginField.Server -> form.server
        LoginField.Username -> form.username
        LoginField.Password -> form.password
    }
    // A key that lands on the message during the step: focus goes back to the field at once, so
    // typed characters (delivered after the key press) reach it; Backspace is applied here.
    val keyOnBanner = Modifier.onPreviewKeyEvent { event ->
        val field = state.errorField ?: return@onPreviewKeyEvent false
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        if (event.key == Key.Backspace) {
            // As in the field: the selection, else the character before the cursor.
            textOf(field).edit {
                when {
                    !selection.collapsed -> delete(selection.min, selection.max)
                    selection.start > 0 -> delete(selection.start - 1, selection.start)
                }
            }
        }
        requesters.getValue(field).requestFocus()
        event.key == Key.Backspace
    }
    // Left out while an attempt runs, so the message coming back is a change screen readers hear.
    fun messageFor(field: LoginField) = state.error?.takeIf { !state.busy && state.errorField == field }
    val submitOnEnter = onEnter(onSubmit)
    // The keyboard's room is taken outside the scroll area, so the viewport shrinks to what is above it and
    // the focused field is scrolled into that; as padding inside the scroll it would leave the viewport full height.
    Box(Modifier.fillMaxSize().windowInsetsPadding(imeInsets()).testTag("screen.login"), contentAlignment = Alignment.Center) {
        // Scrolls when the keyboard leaves too little room; the focused field is brought into view.
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(contentPadding(PaddingValues(horizontal = 16.dp, vertical = 24.dp))),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // The web client's sign-in card (jf-web styles.css .jf-auth-card).
            Column(
                Modifier.widthIn(max = 400.dp).fillMaxWidth().testTag("login.card")
                    .background(JfColors.Paper, RoundedCornerShape(8.dp))
                    .border(1.dp, JfColors.Border, RoundedCornerShape(8.dp))
                    .padding(28.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(AppIcons.Logo, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(AppInfo.NAME, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                }
                Spacer(Modifier.height(10.dp))
                Text("Please Sign In", fontSize = 13.sp, color = JfColors.TextMuted)
                Spacer(Modifier.height(20.dp))
                // Always present, so a message appearing or being replaced inside it changes the live
                // region itself, which is what screen readers announce.
                Column(Modifier.testTag("login.errorRegion").semantics { liveRegion = LiveRegionMode.Polite }) {
                    if (state.error != null) {
                        // A new message for every attempt that ends, even with the same words.
                        key(state.attempt) {
                            ErrorBanner(
                                state.error,
                                Modifier.focusRequester(bannerRequester)
                                    .focusProperties { canFocus = stepping }
                                    .onFocusChanged { bannerFocused = it.isFocused }
                                    .then(keyOnBanner)
                                    .focusable(),
                            )
                        }
                    }
                }
                if (state.error != null) {
                    if (state.localNetworkDenied && onOpenSettings != null) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onOpenSettings,
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp).testTag("login.openSettings"),
                        ) {
                            Text("Open Settings", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
                val server = remember { MutableInteractionSource() }
                BasicTextField(
                    state = form.server,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = ServerKeyboard,
                    textStyle = fieldText,
                    cursorBrush = SolidColor(JfColors.Accent),
                    decorator = fieldDecorator("Server", server, messageFor(LoginField.Server), placeholder = "http://192.168.1.10:8096", empty = form.server.text.isEmpty()),
                    interactionSource = server,
                    modifier = Modifier.fillMaxWidth().testTag("login.server").focusRequester(requesters.getValue(LoginField.Server)).then(tracksFocus(LoginField.Server)).then(nextOnEnter),
                )
                if (sendsPasswordInClear(form.server.text.toString())) {
                    Text(
                        "This address uses plain http:// over the internet, so your password is sent unencrypted.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 6.dp).testTag("login.insecure"),
                    )
                }
                Spacer(Modifier.height(14.dp))
                val username = remember { MutableInteractionSource() }
                BasicTextField(
                    state = form.username,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = UsernameKeyboard,
                    textStyle = fieldText,
                    cursorBrush = SolidColor(JfColors.Accent),
                    decorator = fieldDecorator("Username", username, messageFor(LoginField.Username)),
                    interactionSource = username,
                    modifier = Modifier.fillMaxWidth().testTag("login.username").focusRequester(requesters.getValue(LoginField.Username)).then(tracksFocus(LoginField.Username)).then(nextOnEnter),
                )
                Spacer(Modifier.height(14.dp))
                val password = remember { MutableInteractionSource() }
                BasicSecureTextField(
                    state = form.password,
                    textStyle = fieldText,
                    cursorBrush = SolidColor(JfColors.Accent),
                    decorator = fieldDecorator("Password", password, messageFor(LoginField.Password)),
                    interactionSource = password,
                    onKeyboardAction = { onSubmit() },
                    modifier = Modifier.fillMaxWidth().testTag("login.password").focusRequester(requesters.getValue(LoginField.Password)).then(tracksFocus(LoginField.Password)).then(submitOnEnter),
                )
                Spacer(Modifier.height(20.dp))
                SignInButton(busy = state.busy, onClick = onSubmit)
            }
        }
    }
}

/**
 * Frames focus stays on the message: Compose Desktop's accessibility bridge syncs on every
 * semantics change, so a few frames let it see focus leave before it comes back.
 */
private const val REFOCUS_FRAMES = 3

internal val ServerKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next,
)

/** The email variation, which keyboards give no word suggestions: a plain text field turned "admin" into "administration". */
internal val UsernameKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = ImeAction.Next,
)

private val fieldText = TextStyle(color = Color.White, fontSize = 14.sp)

/**
 * The label, then the box: `#141414`, a 1dp border that turns accent on focus, radius 4, padding
 * 10×12, as the web's inputs. The label is part of the field, so it names it for screen readers
 * the way a Material label does, and what was typed is still read out. [message], the error this
 * field should fix, is read with it; sighted users see it in the banner, so it isn't drawn.
 */
private fun fieldDecorator(
    label: String,
    interaction: MutableInteractionSource,
    message: String? = null,
    placeholder: String? = null,
    empty: Boolean = false,
) =
    TextFieldDecorator { inner ->
        val focused by interaction.collectIsFocusedAsState()
        Column {
            Text(label, fontSize = 12.sp, color = JfColors.TextMuted, modifier = Modifier.padding(bottom = 5.dp))
            if (message != null) Box(Modifier.semantics { text = AnnotatedString(message) })
            Box(
                Modifier.fillMaxWidth()
                    .background(Color(0xFF141414), RoundedCornerShape(4.dp))
                    .border(1.dp, if (focused) JfColors.Accent else MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (placeholder != null && empty) {
                    // One line, like the text it stands for, so the field keeps the others' height.
                    Text(placeholder, style = fieldText.copy(color = JfColors.TextMuted.copy(alpha = 0.6f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                inner()
            }
        }
    }


/** Scrolled into view when it appears: on a phone with the keyboard up the top of the card is often off screen. */
@Composable
private fun ErrorBanner(message: String, focus: Modifier) {
    val scrollTo = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { scrollTo.bringIntoView() }
    Box(
        Modifier.testTag("login.banner").fillMaxWidth().bringIntoViewRequester(scrollTo).then(focus)
            .background(JfColors.Error.copy(alpha = 0.18f), RoundedCornerShape(4.dp))
            .border(1.dp, JfColors.Error.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            message,
            fontSize = 13.sp,
            color = JfColors.ErrorText,
            modifier = Modifier.testTag("login.error"),
        )
    }
}

@Composable
private fun SignInButton(busy: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Button(
        onClick = onClick,
        enabled = !busy,
        shape = RoundedCornerShape(4.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (hovered) JfColors.AccentHover else JfColors.Accent, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        interactionSource = interaction,
        // At least the web's 40dp, taller when large text needs it.
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("login.submit"),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
        } else {
            Text("Sign In", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

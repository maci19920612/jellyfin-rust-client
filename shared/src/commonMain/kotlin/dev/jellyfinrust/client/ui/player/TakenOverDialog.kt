package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogProperties
import dev.jellyfinrust.client.playback.TakenOver
import dev.jellyfinrust.client.playback.takenOverText

/** Says why the player has closed: another device goes on with the playback. */
@Composable
fun TakenOverDialog(playback: TakenOver, onDismiss: () -> Unit) {
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onDismiss, Modifier.focusRequester(focus).testTag("takenOver.ok")) { Text("OK") }
            LaunchedEffect(Unit) { focus.requestFocus() } // Enter and Escape work without a click first
        },
        modifier = Modifier.testTag("takenOver").onKeyEvent { event ->
            (event.key == Key.Escape && event.type == KeyEventType.KeyDown).also { if (it) onDismiss() }
        },
        title = { Text("Playback continued on another device", Modifier.semantics { heading() }) },
        text = { Text(takenOverText(playback), Modifier.verticalScroll(rememberScrollState()).testTag("takenOver.text")) },
        // It comes up under a finger that was on the player: only an answer closes it.
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

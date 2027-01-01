package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Asks whether [next] plays, after the episode before it has ended. It takes the place of the whole
 * player, picture included, so the device's screen can turn off while nobody answers. The keyboard is
 * on "Play next" from the start (on Android after a touch: from the first key press), and the arrows go between the answers; F and Escape do what
 * they do in the player (Escape leaves fullscreen first).
 */
@Composable
fun NextEpisodeQuestion(
    next: EpisodeLink,
    onPlay: () -> Unit,
    onExit: () -> Unit,
    fullscreen: Boolean = false,
    onToggleFullscreen: () -> Unit = {},
    inPip: Boolean = false,
) {
    if (inPip) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).testTag("screen.nextQuestion.pip").padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(TITLE, color = Color.White, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                Text(next.label, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            }
        }
        return
    }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(
        Modifier.fillMaxSize().background(Color.Black).testTag("screen.nextQuestion")
            .semantics { paneTitle = TITLE } // read out when it appears
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    // By order and not by place: the buttons are below each other where the screen is narrow.
                    Key.Escape -> if (fullscreen) onToggleFullscreen() else onExit()
                    Key.F -> onToggleFullscreen()
                    Key.DirectionLeft, Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Previous)
                    Key.DirectionRight, Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Next)
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(TITLE, color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
            Text(next.label, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                Button(
                    onPlay,
                    Modifier.focusRequester(focus).semantics { contentDescription = "Play next: ${next.label}" }.testTag("nextQuestion.play"),
                ) { Text("Play next") }
                OutlinedButton(onExit, Modifier.testTag("nextQuestion.exit"), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) { Text("Exit", color = Color.White) }
            }
        }
    }
}

private const val TITLE = "Play the next episode?"

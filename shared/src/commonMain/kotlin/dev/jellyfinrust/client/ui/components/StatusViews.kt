package dev.jellyfinrust.client.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import dev.jellyfinrust.client.ui.navigation.LoadStatus
import dev.jellyfinrust.client.ui.theme.JfColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Data that is loading, loaded, or failed to load. */
sealed interface Loadable<out T> {
    /** The saved copy is being read: over in an instant, so nothing is shown for it. */
    data object Opening : Loadable<Nothing>
    data object Loading : Loadable<Nothing>
    data class Ready<T>(val value: T) : Loadable<T>
    data class Failed(val message: String) : Loadable<Nothing>
}

fun Loadable<*>.status(): LoadStatus = when (this) {
    Loadable.Opening, Loadable.Loading -> LoadStatus.Loading
    is Loadable.Failed -> LoadStatus.Failed
    is Loadable.Ready -> LoadStatus.Loaded
}

@Composable
fun <T> LoadableContent(state: Loadable<T>, onRetry: () -> Unit, content: @Composable (T) -> Unit) {
    when (state) {
        Loadable.Opening -> Box(Modifier.fillMaxSize())
        Loadable.Loading -> Box(Modifier.fillMaxSize().testTag("loading"), contentAlignment = Alignment.Center) {
            PageSpinner()
        }
        // In a list, so it can be swiped down like the content (see PullRefresh).
        is Loadable.Failed -> LazyColumn(Modifier.fillMaxSize()) {
            item { Box(Modifier.fillParentMaxSize()) { ErrorView(state.message, onRetry) } }
        }
        is Loadable.Ready -> content(state.value)
    }
}

@Composable
fun ErrorView(message: String, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onRetry) { Text("Retry") }
        }
    }
}

@Composable
fun EmptyView(message: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/**
 * The web client's spinner (jf-web `.jf-page-spinner`): a 4dp ring, white 14%, with an accent arc
 * over its top and right turning every 0.8s. The turn is a layer rotation, so a frame redraws one
 * cached ring and recomposes nothing.
 */
@Composable
fun PageSpinner(size: Dp = 52.dp, modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition(label = "spinner").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing)),
        label = "turn",
    )
    Canvas(
        modifier.testTag("loading.spinner").size(size).progressSemantics()
            .graphicsLayer { rotationZ = turn },
    ) {
        val stroke = 4.dp.toPx()
        val inset = stroke / 2
        val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
        drawArc(Color.White.copy(alpha = 0.14f), 0f, 360f, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke))
        // The CSS colours border-top and border-right: from 135° before 12 o'clock round to 45° after 3.
        drawArc(JfColors.Accent, -135f, 180f, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke))
    }
}

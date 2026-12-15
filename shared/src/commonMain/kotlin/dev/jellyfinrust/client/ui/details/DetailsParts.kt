package dev.jellyfinrust.client.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import dev.jellyfinrust.client.ui.navigation.StackedPosterBelow
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import coil3.compose.AsyncImage
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.ui.components.Poster

/** Dimmed backdrop, poster, title, metadata line, actions and overview. */
@Composable
fun DetailsHeader(
    item: BaseItemDto,
    backdropModel: Any?,
    posterModel: Any?,
    actions: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < StackedPosterBelow
        if (backdropModel != null) {
            AsyncImage(
                backdropModel, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize().alpha(0.35f),
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.background)),
                ),
            )
        }
        // Wide: the poster beside the text. Narrow (phones): the poster above it, so the text keeps its width.
        val text: @Composable () -> Unit = {
            Text(item.name, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("details.title"))
            val meta = metadataLine(item)
            if (meta.isNotEmpty()) Text(meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
            actions()
            item.overview?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp).testTag("details.overview"))
            }
            Box(Modifier.height(4.dp))
        }
        if (compact) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Poster(posterModel, item.name, Modifier.width(160.dp))
                text()
            }
        } else {
            Row(Modifier.padding(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 32.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Poster(posterModel, item.name, Modifier.width(200.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { text() }
            }
        }
    }
}

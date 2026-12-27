package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JfColors

/**
 * A strip above a screen that says the app is in offline mode, and why items are greyed out. Takes
 * no room while [offline] is false. Its text keeps clear of the top and the sides of [insets], while
 * its background reaches behind the bars; what is below it no longer needs the top inset then.
 */
@Composable
fun OfflineIndicator(offline: Boolean, modifier: Modifier = Modifier, insets: PaddingValues = PaddingValues(0.dp)) {
    val direction = LocalLayoutDirection.current
    // Always present, so the message appearing inside it changes the live region itself, which is
    // what screen readers announce (Compose for desktop has no live regions: there it is only read).
    // It merges the message because iOS announces only a region's own label; empty, it must not be a stop for the reader.
    Box(modifier.fillMaxWidth().testTag("offline.region").semantics(mergeDescendants = offline) { liveRegion = LiveRegionMode.Polite }) {
        if (offline) {
            Row(
                Modifier.fillMaxWidth().background(JfColors.Paper)
                    .padding(
                        start = insets.calculateStartPadding(direction) + 24.dp,
                        top = insets.calculateTopPadding() + 8.dp,
                        end = insets.calculateEndPadding(direction) + 24.dp,
                        bottom = 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.CloudOff, contentDescription = null, modifier = Modifier.size(18.dp), tint = JfColors.TextMuted)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Offline mode: only downloaded items can be played",
                    style = MaterialTheme.typography.labelMedium,
                    color = JfColors.Text,
                )
            }
        }
    }
}

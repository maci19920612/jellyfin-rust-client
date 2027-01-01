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
import androidx.compose.material3.TextButton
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
 *
 * When [localNetworkDenied] is true, it explains that local-network permission is missing instead of
 * showing the plain offline message, with an action button to allow it or open Settings.
 */
@Composable
fun OfflineIndicator(
    offline: Boolean,
    modifier: Modifier = Modifier,
    insets: PaddingValues = PaddingValues(0.dp),
    localNetworkDenied: Boolean = false,
    localNetworkPermanentlyDenied: Boolean = false,
    onLocalNetworkAction: (() -> Unit)? = null,
) {
    val direction = LocalLayoutDirection.current
    val showAction = localNetworkDenied && onLocalNetworkAction != null
    val message = when {
        localNetworkDenied && localNetworkPermanentlyDenied ->
            "Android blocks access to your server on the local network. Allow Nearby devices in the app's permissions."
        localNetworkDenied ->
            "Your server is on the local network. Android needs your permission to reach it."
        else ->
            "Offline mode: only downloaded items can be played"
    }
    // Always present, so the message appearing inside it changes the live region itself, which is
    // what screen readers announce (Compose for desktop has no live regions: there it is only read).
    // Without an action button it merges the message because iOS announces only a region's own label;
    // empty, it must not be a stop for the reader. With a button, keep the button unmerged so it stays clickable.
    Box(modifier.fillMaxWidth().testTag("offline.region").semantics(mergeDescendants = offline && !showAction) { liveRegion = LiveRegionMode.Polite }) {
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
                    message,
                    style = MaterialTheme.typography.labelMedium,
                    color = JfColors.Text,
                    modifier = Modifier.weight(1f),
                )
                if (showAction) {
                    TextButton(
                        onClick = onLocalNetworkAction,
                        modifier = Modifier.testTag("offline.localNetworkAction"),
                    ) {
                        Text(if (localNetworkPermanentlyDenied) "Open Settings" else "Allow")
                    }
                }
            }
        }
    }
}

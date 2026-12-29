package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.ui.theme.AppIcons

/**
 * The navigation column on the left. [libraries] fills the space between Home and Downloads.
 */
@Composable
fun Sidebar(
    homeSelected: Boolean,
    downloadsSelected: Boolean,
    downloadsBadge: Int,
    onHome: () -> Unit,
    onDownloads: () -> Unit,
    onSignOut: () -> Unit,
    showHome: Boolean = true,
    modifier: Modifier = Modifier,
    /** Kept clear inside the column, whose background still reaches behind the bars. */
    insets: WindowInsets = WindowInsets(0),
    settingsSelected: Boolean = false,
    onSettings: () -> Unit = {},
    libraries: @Composable ColumnScope.() -> Unit = {},
) {
    BoxWithConstraints(
        modifier
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .windowInsetsPadding(insets)
            .padding(12.dp)
            .testTag("sidebar"),
    ) {
        // A phone on its side with a large font has no room left for the libraries: everything scrolls there.
        val low = maxHeight < LOW_SIDEBAR * LocalDensity.current.fontScale
        Column(if (low) Modifier.verticalScroll(rememberScrollState()) else Modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                AppInfo.NAME,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            )
            // Takes the room left above Settings and Sign out; many libraries scroll, Downloads stays right below them.
            Column(if (low) Modifier else Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showHome) SidebarItem(Icons.Filled.Home, "Home", homeSelected, onHome, "nav.home")
                Column(
                    if (low) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    content = libraries,
                )
                SidebarItem(
                    AppIcons.Download,
                    if (downloadsBadge > 0) "Downloads ($downloadsBadge)" else "Downloads",
                    downloadsSelected,
                    onDownloads,
                    "nav.downloads",
                )
            }
            SidebarItem(Icons.Filled.Settings, "Settings", settingsSelected, onSettings, "nav.settings")
            SidebarItem(Icons.AutoMirrored.Filled.ExitToApp, "Sign out", null, onSignOut, "nav.signOut")
        }
    }
}

/** The least height, at the normal font size, that leaves room for a library between the other entries. */
private val LOW_SIDEBAR = 270.dp

/** An entry of the sidebar: a place in the app, [selected] while it is shown, or an action (null), which is never selected. */
@Composable
fun SidebarItem(icon: ImageVector, label: String, selected: Boolean?, onClick: () -> Unit, tag: String) {
    val colors = MaterialTheme.colorScheme
    val highlighted = selected == true
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (highlighted) colors.surfaceVariant else colors.surfaceContainer)
            .then(
                // A tab, as Material's own drawer items are: screen readers then say which one is selected, and nothing about the others.
                if (selected == null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.selectable(selected, role = Role.Tab, onClick = onClick),
            )
            .padding(horizontal = 10.dp, vertical = 9.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = if (highlighted) colors.primary else colors.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (highlighted) colors.onSurface else colors.onSurfaceVariant)
    }
}

@Composable
fun BackButton(onBack: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(
        modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Back", onClick = onBack)
            .testTag("nav.back"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
    }
}

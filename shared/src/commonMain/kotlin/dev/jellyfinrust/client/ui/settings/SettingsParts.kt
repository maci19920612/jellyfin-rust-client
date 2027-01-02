package dev.jellyfinrust.client.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.components.contentPadding
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JfColors

/**
 * A scrolling screen of settings: rows from edge to edge, with a line above the first and below each. Its name is in the
 * bar above it ([settingsTitle]).
 */
@Composable
fun SettingsPage(tag: String, content: @Composable ColumnScope.() -> Unit) {
    val padding = contentPadding(PaddingValues(bottom = 16.dp))
    Column(
        Modifier.fillMaxSize().testTag(tag).verticalScroll(rememberScrollState())
            .padding(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
    ) {
        SettingsDivider()
        content()
    }
}

@Composable
private fun SettingsDivider() = HorizontalDivider(Modifier.testTag("settings.divider"), color = JfColors.Text.copy(alpha = 0.18f))

/** A row that opens a screen of settings: its [icon], its name and, on a second line, what the setting is set to or what is behind it. */
@Composable
fun SettingRow(icon: ImageVector, title: String, value: String, tag: String, onClick: () -> Unit) {
    SettingsRow(Modifier.clickable(role = Role.Button, onClick = onClick).testTag(tag)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        RowText(title, value, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A row showing the app's version and commit (plus optional server info); clicking it copies them for a bug report. */
@Composable
fun VersionRow(versionText: String, serverText: String?, copied: Boolean, onCopy: () -> Unit) {
    SettingsRow(
        Modifier.clickable(role = Role.Button, onClickLabel = "Copy version info", onClick = onCopy).testTag("settings.version"),
    ) {
        Icon(AppIcons.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text("Version")
            Text(versionText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (serverText != null) {
                Text(serverText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (copied) {
            Row(
                Modifier.testTag("settings.version.copied").semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Copied", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        } else {
            Icon(AppIcons.ContentCopy, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A setting that is on or off; [detail] says more about it on a second line. */
@Composable
fun SwitchRow(title: String, detail: String?, tag: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingsRow(Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange).testTag(tag)) {
        RowText(title, detail, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null) // the whole row is the button
    }
}

/** One answer of a [ChoiceSettingScreen]; [detail] says more about it on a second line. */
data class SettingOption<T>(val value: T, val label: String, val detail: String? = null)

/** The screen of a setting with a few answers; the one in use has a check mark. The screen's test tag is `screen.` and [tag], an option's [tag] and its value. */
@Composable
fun <T> ChoiceSettingScreen(tag: String, options: List<SettingOption<T>>, selected: T, onSelect: (T) -> Unit) {
    SettingsPage("screen.$tag") {
        Column(Modifier.selectableGroup()) {
            for (option in options) {
                val isSelected = option.value == selected
                SettingsRow(Modifier.selectable(isSelected, role = Role.RadioButton) { onSelect(option.value) }.testTag("$tag.${option.value}")) {
                    RowText(option.label, option.detail, Modifier.weight(1f), if (isSelected) MaterialTheme.colorScheme.primary else Color.Unspecified)
                    // Its room is kept in every row, so the text doesn't wrap differently once it is chosen.
                    Box(Modifier.size(24.dp)) {
                        if (isSelected) Icon(Icons.Filled.Check, contentDescription = null, Modifier.testTag("$tag.check"), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(sidePadding()).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
    SettingsDivider()
}

@Composable
private fun RowText(title: String, detail: String?, modifier: Modifier, color: Color = Color.Unspecified) = Column(modifier) {
    Text(title, color = color)
    detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** Keeps text and icons off the screen's sides and clear of a cutout there, while the row behind them reaches the edge. */
@Composable
private fun sidePadding(): PaddingValues {
    val padding = contentPadding(PaddingValues(horizontal = 24.dp))
    val direction = LocalLayoutDirection.current
    return PaddingValues(start = padding.calculateStartPadding(direction), end = padding.calculateEndPadding(direction))
}

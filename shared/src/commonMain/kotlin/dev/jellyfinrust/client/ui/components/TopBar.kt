package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.ui.theme.AppIcons
import dev.jellyfinrust.client.ui.theme.JfColors

/** A place in the top bar, or in the user menu when the window is narrow. */
data class NavLink(
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val tag: String,
    val onClick: () -> Unit,
)

/** Below this width the links leave the bar for the user menu (the web hides them; the app needs them). */
internal val NARROW_BAR = 640.dp

/**
 * The web client's header (jf-web `.jf-header`): back, the brand (which goes Home), one link per
 * library and Downloads on the left; on the right the avatar, which opens the user menu.
 * [onBack] null hides the back button.
 */
@Composable
fun TopBar(
    links: List<NavLink>,
    onHome: () -> Unit,
    onSignOut: () -> Unit,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < NARROW_BAR
        Row(
            Modifier.testTag("topbar").fillMaxWidth().height(48.dp)
                .background(JfColors.Paper.copy(alpha = 0.92f))
                .drawBehind {
                    val y = size.height - 0.5.dp.toPx()
                    drawLine(Color.White.copy(alpha = 0.06f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                }
                .padding(horizontal = if (narrow) 12.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                BackIconButton(onBack)
                Spacer(Modifier.width(8.dp))
            }
            Brand(onHome)
            if (narrow) {
                Spacer(Modifier.weight(1f))
            } else {
                Spacer(Modifier.width(8.dp))
                // Many libraries scroll sideways rather than push the avatar off the bar.
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    links.forEachIndexed { i, link ->
                        if (i > 0) Spacer(Modifier.width(4.dp))
                        BarLink(link)
                    }
                }
            }
            UserMenu(links = if (narrow) links else emptyList(), onSignOut = onSignOut)
        }
    }
}

/** Hover and keyboard focus show the same highlight, as the web's :hover. */
@Composable
private fun highlighted(interaction: MutableInteractionSource): Boolean {
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    return hovered || focused
}

@Composable
private fun BackIconButton(onBack: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val lit = highlighted(interaction)
    Box(
        Modifier.testTag("nav.back").size(36.dp).clip(CircleShape)
            .background(if (lit) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onBack),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            modifier = Modifier.size(20.dp),
            tint = if (lit) Color.White else Color.White.copy(alpha = 0.86f),
        )
    }
}

@Composable
private fun Brand(onHome: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.testTag("nav.home").clip(RoundedCornerShape(4.dp))
            .background(if (highlighted(interaction)) Color.White.copy(alpha = 0.07f) else Color.Transparent)
            .clickable(interaction, indication = null, role = Role.Button, onClickLabel = "Home", onClick = onHome)
            .padding(start = 4.dp, top = 6.dp, end = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(AppIcons.Logo, contentDescription = null, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(8.dp))
        Text(AppInfo.NAME, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun BarLink(link: NavLink) {
    val interaction = remember { MutableInteractionSource() }
    val lit = highlighted(interaction)
    val color = when {
        link.selected -> JfColors.Accent
        lit -> Color.White
        else -> Color.White.copy(alpha = 0.85f)
    }
    Row(
        Modifier.testTag(link.tag).clip(RoundedCornerShape(4.dp))
            .background(if (lit) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .selectable(link.selected, interaction, indication = null, role = Role.Tab, onClick = link.onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(link.icon, contentDescription = null, modifier = Modifier.size(17.dp), tint = color)
        Spacer(Modifier.width(6.dp))
        Text(link.label, color = color, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** The 30dp accent avatar and its menu (jf-web `.jf-user-menu`): [links] above a divider, then Sign out. */
@Composable
private fun UserMenu(links: List<NavLink>, onSignOut: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        val interaction = remember { MutableInteractionSource() }
        Box(
            Modifier.testTag("nav.user").padding(start = 4.dp).size(30.dp).clip(CircleShape)
                .background(if (highlighted(interaction)) JfColors.AccentHover else JfColors.Accent)
                .clickable(interaction, indication = null, role = Role.Button) { open = !open }
                .semantics { contentDescription = "User menu" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Person, contentDescription = null, modifier = Modifier.size(20.dp), tint = Color.White)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.width(220.dp),
            offset = DpOffset(0.dp, 9.dp),
            shape = RoundedCornerShape(6.dp),
            containerColor = JfColors.Paper,
            tonalElevation = 0.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        ) {
            for (link in links) {
                MenuEntry(link.icon, link.label, link.tag, selected = link.selected) {
                    open = false
                    link.onClick()
                }
            }
            if (links.isNotEmpty()) {
                Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.12f)))
            }
            MenuEntry(AppIcons.Logout, "Sign out", "nav.signOut", selected = null) {
                open = false
                onSignOut()
            }
        }
    }
}

/** A menu row; [selected] null for an action, true/false for a place (the current one in accent). */
@Composable
private fun MenuEntry(icon: ImageVector, label: String, tag: String, selected: Boolean?, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val color = if (selected == true) JfColors.Accent else Color(0xFFE6E6E6)
    val action = if (selected == null) {
        Modifier.clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
    } else {
        Modifier.selectable(selected, interaction, indication = null, role = Role.Tab, onClick = onClick)
    }
    Row(
        Modifier.testTag(tag).fillMaxWidth()
            .background(if (highlighted(interaction)) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .then(action)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = color)
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = color,
            fontSize = 13.5.sp,
            fontWeight = if (selected == true) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

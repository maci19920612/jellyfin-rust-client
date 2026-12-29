package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.ui.navigation.SystemBackHandler
import dev.jellyfinrust.client.ui.navigation.isCompactWidth
import kotlinx.coroutines.launch

/**
 * The navigation around a screen. Wide windows keep [navigation] as a permanent column on the left;
 * narrow ones (phones) show a bar with a hamburger that opens it as a modal drawer. [navigation]
 * gets the modifier to size itself with, a function that closes the drawer (a no-op when it is
 * permanent) and the [insets] to keep clear of. [content] is told whether the window is narrow, and
 * finds what it must keep clear of in [LocalContentInsets]: the shell's own bar and column already
 * keep clear of the top and the side they sit on. [barExtra] sits in the narrow bar after the
 * hamburger, for the screen's back button; [title] is the screen's name, for one that has no title of its own.
 */
@Composable
fun NavShell(
    navigation: @Composable (modifier: Modifier, close: () -> Unit, insets: WindowInsets) -> Unit,
    modifier: Modifier = Modifier,
    barExtra: @Composable () -> Unit = {},
    title: String? = null,
    /** Whether this is a screen the navigation leads to. Narrow windows show the hamburger, and let the drawer be swiped open, only there. */
    topLevel: Boolean = true,
    insets: WindowInsets = appInsets(),
    /** Takes Back while the drawer is open; the platform's own unless a test supplies one. */
    backHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { enabled, onBack -> SystemBackHandler(enabled, onBack) },
    content: @Composable (compact: Boolean) -> Unit,
) {
    // One call site for the screen, moved between the two layouts: crossing the breakpoint (a rotation,
    // a resized window, split screen) must not rebuild it, losing its scroll, focus and loaded data.
    val currentContent by rememberUpdatedState(content)
    val screen = remember { movableContentOf { compact: Boolean -> currentContent(compact) } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (!isCompactWidth(maxWidth)) {
            Row(Modifier.fillMaxSize()) {
                navigation(Modifier.width(220.dp).fillMaxHeight(), {}, insets.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                Box(Modifier.weight(1f).fillMaxSize()) {
                    CompositionLocalProvider(LocalContentInsets provides insets.only(WindowInsetsSides.End + WindowInsetsSides.Vertical).asPaddingValues()) {
                        screen(false)
                    }
                }
            }
            return@BoxWithConstraints
        }
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val menuFocus = remember { FocusRequester() }
        // Back, Escape or choosing an entry: focus returns to the button that opened it.
        val close: () -> Unit = { scope.launch { drawer.close(); if (topLevel) runCatching { menuFocus.requestFocus() } } }
        val shown = drawer.currentValue != DrawerValue.Closed || drawer.targetValue != DrawerValue.Closed
        backHandler(shown, close)
        // A deeper screen opened from under an open drawer (by keyboard focus, say) leaves nothing to dismiss: close it at once.
        LaunchedEffect(topLevel) { if (!topLevel) drawer.snapTo(DrawerValue.Closed) }
        ModalNavigationDrawer(
            modifier = Modifier.onPreviewKeyEvent {
                if (shown && it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false
            },
            drawerContent = {
                // The sheet keeps its size so the drawer's anchors hold; the entries are not composed
                // while it is closed, so they are neither tappable nor read out off screen.
                // Also while it is dragged part of the way open, or the sheet would be empty until the halfway point.
                val sheetPx = with(LocalDensity.current) { 280.dp.toPx() }
                // Derived, so only a change of the answer recomposes, not every frame of the drag.
                val dragged by remember(drawer, sheetPx) { derivedStateOf { drawer.currentOffset.let { !it.isNaN() && it > -sheetPx + 0.5f } } }
                ModalDrawerSheet(
                    modifier = Modifier.width(280.dp),
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    windowInsets = WindowInsets(0),
                ) { if (shown || dragged) navigation(Modifier.fillMaxSize(), close, insets.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)) }
            },
            drawerState = drawer,
            // Still on while it is open, so a tap on the scrim closes it.
            gesturesEnabled = topLevel || shown,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                        .then(if (title != null) Modifier.heightIn(min = 48.dp) else Modifier.height(48.dp)).padding(horizontal = 4.dp).testTag("nav.bar"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (topLevel) {
                        IconButton(
                            { scope.launch { drawer.open() } },
                            Modifier.focusRequester(menuFocus).semantics { stateDescription = if (shown) "Expanded" else "Collapsed" }.testTag("nav.menu"),
                        ) {
                            Icon(Icons.Filled.Menu, contentDescription = "Open navigation menu")
                        }
                    }
                    // A name starts at the same place on every screen that has one: after a button as wide as the menu's.
                    if (title != null && !topLevel) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { barExtra() } else barExtra()
                    // Deeper screens show only the way back, and their name if they gave it.
                    if (title != null) {
                        ScreenTitle(title, Modifier.weight(1f).padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp))
                    } else if (topLevel) {
                        Text(
                            AppInfo.NAME,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    CompositionLocalProvider(LocalContentInsets provides insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom).asPaddingValues()) {
                        screen(true)
                    }
                }
            }
        }
    }
}

/** A screen's name in the bar above it. A long one, or large text, takes a second line. */
@Composable
fun ScreenTitle(title: String, modifier: Modifier = Modifier) = Text(
    title,
    style = MaterialTheme.typography.titleLarge,
    fontWeight = FontWeight.SemiBold,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier.semantics { heading() }.testTag("screen.title"),
)

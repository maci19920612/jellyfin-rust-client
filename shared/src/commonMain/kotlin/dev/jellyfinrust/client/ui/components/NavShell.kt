package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.rememberCoroutineScope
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
 * gets the modifier to size itself with and a function that closes the drawer (a no-op when it is
 * permanent). [content] is told whether the window is narrow. [barExtra] sits in the narrow bar after the hamburger, for the screen's back button.
 */
@Composable
fun NavShell(
    navigation: @Composable (modifier: Modifier, close: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    barExtra: @Composable () -> Unit = {},
    /** Takes Back while the drawer is open; the platform's own unless a test supplies one. */
    backHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { enabled, onBack -> SystemBackHandler(enabled, onBack) },
    content: @Composable (compact: Boolean) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (!isCompactWidth(maxWidth)) {
            Row(Modifier.fillMaxSize()) {
                navigation(Modifier.width(220.dp).fillMaxHeight()) {}
                Box(Modifier.weight(1f).fillMaxSize()) { content(false) }
            }
            return@BoxWithConstraints
        }
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val close: () -> Unit = { scope.launch { drawer.close() } }
        val shown = drawer.currentValue != DrawerValue.Closed || drawer.targetValue != DrawerValue.Closed
        backHandler(shown, close)
        ModalNavigationDrawer(
            drawerContent = {
                // The sheet keeps its size so the drawer's anchors hold; the entries are not composed
                // while it is closed, so they are neither tappable nor read out off screen.
                ModalDrawerSheet(
                    modifier = Modifier.width(280.dp),
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    windowInsets = WindowInsets(0),
                ) { if (shown) navigation(Modifier.fillMaxSize(), close) }
            },
            drawerState = drawer,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ scope.launch { drawer.open() } }, Modifier.testTag("nav.menu")) {
                        Icon(Icons.Filled.Menu, contentDescription = "Open navigation menu")
                    }
                    barExtra()
                    Text(
                        AppInfo.NAME,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { content(true) }
            }
        }
    }
}

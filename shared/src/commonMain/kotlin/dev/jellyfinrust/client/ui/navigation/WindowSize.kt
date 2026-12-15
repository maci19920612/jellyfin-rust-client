package dev.jellyfinrust.client.ui.navigation

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Material's compact width class ends here: below it (every phone in portrait) the navigation
 * hides behind a hamburger, from it up (tablets, desktop windows) the sidebar stays. The web client
 * has no sidebar, so there is no breakpoint of its own to follow.
 */
val CompactWidthLimit = 600.dp

fun isCompactWidth(width: Dp): Boolean = width < CompactWidthLimit

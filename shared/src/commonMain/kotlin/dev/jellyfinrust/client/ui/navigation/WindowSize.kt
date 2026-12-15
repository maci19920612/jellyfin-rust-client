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

/*
 * Per-part thresholds on the width a screen's content gets, which is the window minus the permanent
 * sidebar (a tablet in portrait: 800 dp - 220 dp = 580 dp). They are separate from the window limit above.
 */

/** Below this the details page stacks the poster above the title; at 580 dp the poster still fits beside it. */
val StackedPosterBelow = 500.dp

/** Below this an episode row is the phone's: a smaller still, and the page margin shrinks to 16 dp. */
val CompactEpisodeRowBelow = 560.dp

/** Below this the downloads page indents seasons and episodes by 16 dp instead of 72 dp. */
val CompactDownloadsBelow = 480.dp

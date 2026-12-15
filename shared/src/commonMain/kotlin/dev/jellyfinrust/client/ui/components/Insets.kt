package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsEndWidth
import androidx.compose.foundation.layout.windowInsetsStartWidth
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** The insets the app keeps clear of: the system bars, the display cutout and the keyboard. Tests supply their own. */
val LocalAppInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
fun appInsets(): WindowInsets = LocalAppInsets.current ?: WindowInsets.safeDrawing

/**
 * What a screen's scrolling content must keep clear of, as content padding: the app is drawn behind
 * the system bars, so lists pad their first and last items with this and scroll under the bars.
 * The shell takes off the sides that a bar of its own already covers.
 */
val LocalContentInsets = compositionLocalOf { PaddingValues(0.dp) }

operator fun PaddingValues.plus(other: PaddingValues): PaddingValues = object : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        this@plus.calculateLeftPadding(layoutDirection) + other.calculateLeftPadding(layoutDirection)
    override fun calculateTopPadding(): Dp = this@plus.calculateTopPadding() + other.calculateTopPadding()
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        this@plus.calculateRightPadding(layoutDirection) + other.calculateRightPadding(layoutDirection)
    override fun calculateBottomPadding(): Dp = this@plus.calculateBottomPadding() + other.calculateBottomPadding()
}

fun PaddingValues.withoutTop(): PaddingValues = object : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = this@withoutTop.calculateLeftPadding(layoutDirection)
    override fun calculateTopPadding(): Dp = 0.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = this@withoutTop.calculateRightPadding(layoutDirection)
    override fun calculateBottomPadding(): Dp = this@withoutTop.calculateBottomPadding()
}

fun PaddingValues.withoutStart(): PaddingValues = object : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        if (layoutDirection == LayoutDirection.Ltr) 0.dp else this@withoutStart.calculateLeftPadding(layoutDirection)
    override fun calculateTopPadding(): Dp = this@withoutStart.calculateTopPadding()
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        if (layoutDirection == LayoutDirection.Rtl) 0.dp else this@withoutStart.calculateRightPadding(layoutDirection)
    override fun calculateBottomPadding(): Dp = this@withoutStart.calculateBottomPadding()
}

/** The padding of [LocalContentInsets] plus the screen's own [padding]. */
@Composable
fun contentPadding(padding: PaddingValues = PaddingValues(0.dp)): PaddingValues = LocalContentInsets.current + padding

/** The semi-transparent dark band behind the bars, so their icons and text read over any content. */
val SystemBarScrim = Color.Black.copy(alpha = 0.45f)

/**
 * Draws [SystemBarScrim] over the area of each system bar (status bar, navigation bar, and the
 * sides when a bar sits there). Takes no touches. Zero-sized while the bars are hidden.
 */
@Composable
fun SystemBarScrims(insets: WindowInsets = WindowInsets.systemBars) {
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().windowInsetsTopHeight(insets).background(SystemBarScrim).testTag("scrim.top"))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsBottomHeight(insets).background(SystemBarScrim).testTag("scrim.bottom"))
        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().windowInsetsStartWidth(insets).background(SystemBarScrim).testTag("scrim.start"))
        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().windowInsetsEndWidth(insets).background(SystemBarScrim).testTag("scrim.end"))
    }
}

package dev.jellyfinrust.client.ui.theme

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The colours of the server's web client (rust-impl/crates/jf-web/styles.css, which copies
 * jellyfin-web's dark theme), so the app looks like it. See docs/superpowers/specs/2026-12-13-web-design-match.md.
 */
object JfColors {
    val Background = Color(0xFF101010)
    /** Cards, menus, the login card. */
    val Paper = Color(0xFF202020)
    val Elevated = Color(0xFF1A1A1A)
    val PosterPlaceholder = Color(0xFF1A1D24)
    val LandscapePlaceholder = Color(0xFF1B1F26)
    val EpisodePlaceholder = Color(0xFF141820)
    val Accent = Color(0xFF00A4DC)
    val AccentHover = Color(0xFF00B5F2)
    val Text = Color(0xFFF0F0F0)
    val TextMuted = Color(0xFFA8A8A8)
    /** Text under a card. */
    val Caption = Color(0xFFEAEAEA)
    val Border = Color.White.copy(alpha = 0.09f)
    /** Error banners: this at 18% behind, 50% as the border, with [ErrorText]. */
    val Error = Color(0xFFC62828)
    val ErrorText = Color(0xFFFCA5A5)
    /** "Mark played" when the item is played. */
    val Played = Color(0xFF4ADE80)
    /** "Favourite" when it is set. */
    val Favourite = Color(0xFFEF5350)
}

internal val JfColorScheme = darkColorScheme(
    primary = JfColors.Accent,
    onPrimary = Color.White,
    secondary = Color(0xFFAA5CC3),
    background = JfColors.Background,
    onBackground = JfColors.Text,
    surface = JfColors.Background,
    onSurface = JfColors.Text,
    surfaceVariant = JfColors.Paper,
    onSurfaceVariant = JfColors.TextMuted,
    surfaceContainer = JfColors.Elevated,
    surfaceContainerHigh = JfColors.Paper,
    // Unfocused text fields and outlined buttons. Brighter than the web's #383838 (1.6:1 on the
    // background) so control edges reach 3:1; cards and dividers keep the faint web border.
    // 3:1 on cards (#202020) too, where a field's border is its only edge.
    outline = Color(0xFF6B6B6B),
    outlineVariant = JfColors.Border,
    // Bare error text and icons need a red that reads on the dark background; banners use Error and ErrorText.
    error = Color(0xFFEF5350),
)

/** The web client's type scale on the platform font (the web falls back to -apple-system, Segoe UI, Roboto). */
val JfTypography = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold), // details title
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold), // sign-in title
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium), // library title
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium), // section titles
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium), // episode names, subtitles
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 19.3.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.5.sp), // sub-captions, metadata
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), // buttons
    labelMedium = TextStyle(fontSize = 13.sp), // captions, menu items
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold), // badges, tags
)

private val JfShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
)

/**
 * With [overscrollEffects], lists, scrolling screens and menus show the platform's effect at their end (stretch, glow or bounce);
 * without, none. Text fields on iOS always bounce when their text is wider than they are: Compose gives no way to change that.
 */
@Composable
fun JellyfinTheme(overscrollEffects: Boolean = false, content: @Composable () -> Unit) {
    // Every list, scrolling screen and menu below takes its effect from here, also one already shown when this changes.
    val overscroll = LocalOverscrollFactory.current.takeIf { overscrollEffects }
    CompositionLocalProvider(LocalOverscrollFactory provides overscroll) {
        MaterialTheme(colorScheme = JfColorScheme, typography = JfTypography, shapes = JfShapes, content = content)
    }
}

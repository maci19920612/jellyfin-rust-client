package dev.jellyfinrust.client.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The web client's tokens (rust-impl/crates/jf-web/styles.css), which the app matches. */
class DesignTokensTest {
    @Test
    fun coloursAreTheWebClients() {
        assertEquals(Color(0xFF101010), JfColors.Background)
        assertEquals(Color(0xFF202020), JfColors.Paper)
        assertEquals(Color(0xFF1A1A1A), JfColors.Elevated)
        assertEquals(Color(0xFF00A4DC), JfColors.Accent)
        assertEquals(Color(0xFF00B5F2), JfColors.AccentHover)
        assertEquals(Color(0xFFF0F0F0), JfColors.Text)
        assertEquals(Color(0xFFA8A8A8), JfColors.TextMuted)
        assertEquals(Color(0xFFC62828), JfColors.Error)
        assertEquals(Color(0xFF4ADE80), JfColors.Played)
        assertEquals(Color(0xFFEF5350), JfColors.Favourite)
    }

    @Test
    fun typeScaleIsTheWebClients() {
        assertEquals(14.sp, JfTypography.bodyMedium.fontSize)
        assertEquals(18.sp, JfTypography.titleMedium.fontSize) // section titles
        assertEquals(20.sp, JfTypography.titleLarge.fontSize) // library title
        assertEquals(24.sp, JfTypography.headlineMedium.fontSize) // details title
        assertEquals(22.sp, JfTypography.headlineSmall.fontSize) // sign-in title
        assertEquals(13.sp, JfTypography.labelLarge.fontSize) // buttons and captions
        assertEquals(12.sp, JfTypography.bodySmall.fontSize) // sub-captions
    }

    @Test
    fun headlinesGetSmallerDownTheScale() {
        val sizes = listOf(JfTypography.headlineLarge, JfTypography.headlineMedium, JfTypography.headlineSmall,
            JfTypography.titleLarge, JfTypography.titleMedium).map { it.fontSize.value }
        assertEquals(sizes.sortedDescending(), sizes)
    }

    @Test
    fun outlinesAndErrorTextReadOnTheDarkBackground() {
        // Unfocused text fields and outlined buttons draw in `outline`; bare error text uses `error`.
        assertTrue(contrast(JfColorScheme.outline, JfColors.Background) >= 3.0, "outline") // WCAG non-text contrast
        // Fields also sit on cards (the sign-in card), and there the border is their only edge.
        assertTrue(contrast(JfColorScheme.outline, JfColors.Paper) >= 3.0, "outline on a card")
        assertTrue(contrast(JfColorScheme.error, JfColors.Background) >= 4.5, "error")
    }

    private fun contrast(a: Color, b: Color): Double {
        fun lum(c: Color): Double {
            fun ch(v: Float) = if (v <= 0.03928f) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
            val o = c.compositeOver(b)
            return 0.2126 * ch(o.red) + 0.7152 * ch(o.green) + 0.0722 * ch(o.blue)
        }
        val (x, y) = lum(a) to lum(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    @Test
    fun everyWebIconBuilds() {
        val icons = listOf(
            AppIcons.SkipPrevious, AppIcons.SkipNext, AppIcons.FastRewind, AppIcons.FastForward,
            AppIcons.ClosedCaption, AppIcons.Replay, AppIcons.Folder, AppIcons.Logout,
            AppIcons.ChevronLeft, AppIcons.ChevronRight, AppIcons.Info, AppIcons.Delete,
        )
        for (icon in icons) {
            assertEquals(24f, icon.viewportWidth, icon.name)
            assertTrue(icon.root.any { it is VectorPath && it.pathData.isNotEmpty() }, icon.name)
        }
    }

    @Test
    fun logoIsTheServersTwoPathGradientMark() {
        val logo = AppIcons.Logo
        assertEquals(512f, logo.viewportWidth)
        assertEquals(2, logo.root.count { it is VectorPath })
    }
}

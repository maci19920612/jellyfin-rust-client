package dev.jellyfinrust.client.ui.navigation

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowSizeTest {
    @Test
    fun phonesAreCompact() {
        for (width in listOf(320, 360, 393, 411, 430, 599)) assertTrue(isCompactWidth(width.dp), "$width dp")
    }

    @Test
    fun tabletsAndDesktopWindowsKeepTheSidebar() {
        for (width in listOf(600, 601, 800, 1024, 1920)) assertFalse(isCompactWidth(width.dp), "$width dp")
    }

    @Test
    fun theBreakpointIsMaterialsCompactLimit() {
        assertTrue(isCompactWidth(CompactWidthLimit - 0.5.dp))
        assertFalse(isCompactWidth(CompactWidthLimit))
    }
}

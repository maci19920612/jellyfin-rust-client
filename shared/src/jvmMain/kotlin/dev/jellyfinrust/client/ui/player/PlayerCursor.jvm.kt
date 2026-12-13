package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.input.pointer.PointerIcon
import java.awt.HeadlessException
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

/** A fully transparent cursor; the default one where AWT can't make cursors (headless). */
private val transparentCursor: PointerIcon by lazy {
    try {
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(image, Point(0, 0), "hidden"))
    } catch (_: HeadlessException) {
        PointerIcon.Default
    }
}

internal actual fun hiddenPointerIcon(): PointerIcon = transparentCursor

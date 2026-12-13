package dev.jellyfinrust.client.player.mpv

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class FrameGeometryTest {
    @Test
    fun wideVideoInASquareIsLetterboxed() {
        assertEquals(IntRect(0, 219, 1000, 781), fitInside(1000, 1000, 1920, 1080))
    }

    @Test
    fun narrowVideoIsPillarboxed() {
        assertEquals(IntRect(200, 0, 600, 300), fitInside(800, 300, 1080, 810))
    }

    @Test
    fun unknownVideoSizeFitsNothing() {
        assertEquals(IntRect.Zero, fitInside(1000, 1000, 0, 0))
        assertEquals(IntRect.Zero, fitInside(0, 0, 1920, 1080))
    }

    @Test
    fun renderSizeIsCappedAtTheVideoSize() {
        val fitted = fitInside(3840, 2160, 1280, 720)
        assertEquals(IntSize(1280, 720), renderSize(fitted.size, 1280, 720))
    }

    @Test
    fun renderWidthIsAMultipleOf16AndKeepsTheAspect() {
        val size = renderSize(IntSize(1000, 562), 1920, 1080)
        assertEquals(992, size.width)
        assertEquals(557, size.height)
        assertEquals(0, renderSize(IntSize(1263, 710), 1920, 1080).width % 16)
    }

    @Test
    fun renderSizeIsAtLeast16By16() {
        assertEquals(IntSize(16, 16), renderSize(IntSize(5, 3), 1920, 1080))
    }
}

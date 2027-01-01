package dev.jellyfinrust.client.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PictureInPictureTest {
    @Test
    fun theWindowHasTheVideosShape() {
        assertEquals(1920 to 1080, pipAspectRatio(1920, 1080))
        assertEquals(1080 to 1920, pipAspectRatio(1080, 1920))
        assertEquals(2560 to 1080, pipAspectRatio(2560, 1080))
    }

    @Test
    fun itIsSixteenToNineUntilTheShapeIsKnown() {
        assertEquals(16 to 9, pipAspectRatio(0, 0))
        assertEquals(16 to 9, pipAspectRatio(1920, 0))
    }

    @Test
    fun shapesThatAndroidRefusesAreCutToTheNearestItTakes() {
        for ((width, height) in listOf(4000 to 1000, 1000 to 4000, 239 to 100, 100 to 239)) {
            val (w, h) = pipAspectRatio(width, height)
            assertTrue(w.toDouble() / h in 1 / 2.39..2.39, "$width:$height gave $w:$h")
            assertEquals(width > height, w > h)
        }
    }
}

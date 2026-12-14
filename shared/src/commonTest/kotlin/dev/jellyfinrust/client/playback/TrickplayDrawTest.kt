package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.TrickplayInfoDto
import kotlin.test.Test
import kotlin.test.assertEquals

class TrickplayDrawTest {
    // A grid that isn't square: 5 columns by 2 rows of 320 x 180 frames.
    private val info = TrickplayInfoDto(320, 180, 5, 2, 30, 10_000, 1)

    @Test
    fun theSheetIsScaledToTheGridAndShiftedToTheTile() {
        // Shown at half size: each frame 160 x 90.
        assertEquals(TileDraw(800f, 180f, 0f, 0f), tileDraw(info, TrickplayTile(0, 0, 0), 160f, 90f))
        assertEquals(TileDraw(800f, 180f, -480f, 0f), tileDraw(info, TrickplayTile(0, 3, 0), 160f, 90f))
        assertEquals(TileDraw(800f, 180f, -640f, -90f), tileDraw(info, TrickplayTile(0, 4, 1), 160f, 90f))
        // The sheet number doesn't move the frame within its sheet.
        assertEquals(TileDraw(800f, 180f, -160f, -90f), tileDraw(info, TrickplayTile(2, 1, 1), 160f, 90f))
    }

    @Test
    fun aSheetIsNeverRequestedLargerThanItsOwnPixels() {
        // Shown at its own size on a 1x screen: 1600 x 360 px, the sheet's own.
        assertEquals(1600 to 360, sheetRequestSize(info, 320f, 1f))
        // Half the size: half the pixels.
        assertEquals(800 to 180, sheetRequestSize(info, 160f, 1f))
        // A dense screen would ask for more than the sheet has: capped.
        assertEquals(1600 to 360, sheetRequestSize(info, 320f, 3f))
    }
}

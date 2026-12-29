package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SubtitleLookTest {
    @Test
    fun subtitlesAreWhiteWithABlackOutlineAndNoBox() {
        val look = assertNotNull(subtitleLook(ownStyle = false))
        assertEquals(0xFFFFFFFF.toInt(), look.text)
        assertEquals(0xFF000000.toInt(), look.outline)
        assertNull(look.background)
    }

    @Test
    fun aStyleTheUserSetUpOnTheDeviceIsKept() = assertNull(subtitleLook(ownStyle = true))
}

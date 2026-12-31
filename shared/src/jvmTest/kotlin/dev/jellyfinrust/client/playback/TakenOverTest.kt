package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TakenOverTest {
    private fun text(title: String?, device: String? = null, client: String? = null) = takenOverText(TakenOver(title, TakenOverBy(device, client)))

    @Test
    fun whatIsNotKnownIsLeftOut() {
        assertEquals("“Dune” is now playing on Living Room TV (Jellyfin Web).", text("Dune", "Living Room TV", "Jellyfin Web"))
        assertEquals("“Dune” is now playing on Living Room TV.", text("Dune", "Living Room TV"))
        assertEquals("“Dune” is now playing on another device (Jellyfin Web).", text("Dune", client = "Jellyfin Web"))
        assertEquals("The video is now playing on another device.", text(null))
        assertEquals("The video is now playing on another device.", text("", " ", "\n"))
    }

    @Test
    fun namesAreOnOneLineAndOfAReadableLength() {
        assertEquals("“Dune” is now playing on Living Room.", text("Dune", " Living\n\n Room "))
        val long = text("a".repeat(5_000), "b".repeat(5_000), "c".repeat(5_000))
        assertTrue(long.length < 250 && "a…”" in long && "b… (" in long && "c…)" in long, long)
    }

    @Test
    fun theLastOneCountsUntilItIsDismissed() {
        val notice = TakenOverNotice()
        val later = TakenOver("B", TakenOverBy("TV"))
        notice.show(TakenOver("A", TakenOverBy("Phone")))
        notice.show(later)
        assertEquals(later, notice.current.value)
        notice.dismiss()
        assertNull(notice.current.value)
    }
}

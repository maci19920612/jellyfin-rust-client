package dev.jellyfinrust.client.player.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IosMpvOptionsTest {
    @Test
    fun thePhoneDecodesInHardwareAndHasSound() {
        val options = iosMpvOptions(simulator = false).toMap()
        assertEquals("videotoolbox", options["hwdec"])
        assertTrue("ao" !in options)
    }

    @Test
    fun theSimulatorDecodesInSoftwareWithoutSound() {
        val options = iosMpvOptions(simulator = true).toMap()
        assertEquals("no", options["hwdec"])
        assertEquals("null", options["ao"])
    }

    @Test
    fun thePhoneLoadsLessAheadThanTheDesktop() {
        assertEquals("64MiB", iosMpvOptions(simulator = false).toMap()["demuxer-max-bytes"])
    }

    @Test
    fun subtitlesKeepToThePicture() {
        val options = iosMpvOptions(simulator = false).toMap()
        assertEquals("no", options["sub-scale-with-window"])
        assertEquals("no", options["sub-use-margins"])
    }
}

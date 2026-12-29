package dev.jellyfinrust.client.player.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvPlayerReleaseTest {
    @Test
    fun theHandleOutlivesTheEventThread() {
        val fake = FakeMpvApi(wakeupsPerEvent = 2) // the first wakeup isn't enough
        val player = MpvPlayer(fake.api, emptyList())
        player.release()
        assertTrue(fake.destroyed)
        assertFalse(fake.destroyedWhileWaiting, "mpv_terminate_destroy ran while the event thread was inside mpv_wait_event")
    }

    @Test
    fun raisedSubtitlesAreMpvsSubPos() {
        val fake = FakeMpvApi()
        val player = MpvPlayer(fake.api, emptyList())
        try {
            player.setSubtitleLift(0.284f)
            player.setSubtitleLift(0f)
            val deadline = System.nanoTime() + 5_000_000_000
            while (fake.properties.size < 2 && System.nanoTime() < deadline) Thread.sleep(5)
            assertEquals(listOf("sub-pos=71", "sub-pos=100"), fake.properties.toList())
        } finally {
            player.release()
        }
    }

    @Test
    fun releaseAfterAPromptShutdown() {
        val fake = FakeMpvApi()
        MpvPlayer(fake.api, emptyList()).release()
        assertTrue(fake.destroyed)
        assertFalse(fake.destroyedWhileWaiting)
    }
}

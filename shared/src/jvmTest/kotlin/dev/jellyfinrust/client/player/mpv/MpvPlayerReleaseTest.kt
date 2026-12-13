package dev.jellyfinrust.client.player.mpv

import kotlin.test.Test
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
    fun releaseAfterAPromptShutdown() {
        val fake = FakeMpvApi()
        MpvPlayer(fake.api, emptyList()).release()
        assertTrue(fake.destroyed)
        assertFalse(fake.destroyedWhileWaiting)
    }
}

package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals

class BufferSizingTest {
    private val mb = 1024 * 1024
    private val ceiling = 144 * mb // Media3's DEFAULT_MUXED_BUFFER_SIZE

    @Test
    fun aBudgetDeviceBuffersAQuarterOfItsHeap() {
        assertEquals(48 * mb, videoBufferBytes(memoryClassMb = 192, ceilingBytes = ceiling))
    }

    @Test
    fun neverBelowWhatSmoothPlaybackNeeds() {
        assertEquals(16 * mb, videoBufferBytes(memoryClassMb = 32, ceilingBytes = ceiling))
    }

    @Test
    fun neverAboveThePlayersOwnDefault() {
        assertEquals(144 * mb, videoBufferBytes(memoryClassMb = 1024, ceilingBytes = ceiling))
    }
}

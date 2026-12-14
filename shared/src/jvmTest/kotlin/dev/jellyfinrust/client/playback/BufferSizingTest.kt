package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals

class BufferSizingTest {
    private val mb = 1024 * 1024

    @Test
    fun aBudgetDeviceBuffersASixthOfItsHeap() {
        assertEquals(32 * mb, videoBufferBytes(memoryClassMb = 192))
    }

    @Test
    fun neverBelowWhatSmoothPlaybackNeeds() {
        assertEquals(16 * mb, videoBufferBytes(memoryClassMb = 64))
    }

    @Test
    fun neverAboveWhatPlaybackUses() {
        assertEquals(64 * mb, videoBufferBytes(memoryClassMb = 1024))
    }
}

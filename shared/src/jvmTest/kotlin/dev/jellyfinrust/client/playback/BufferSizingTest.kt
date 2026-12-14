package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals

class BufferSizingTest {
    private val mb = 1024 * 1024
    private val streamDefault = 144_310_272 // Media3's default for a muxed stream
    private val localDefault = 32_899_072 // and for a local file

    @Test
    fun aStreamOnABudgetTabletIsCappedAtAQuarterOfTheHeap() {
        assertEquals(48 * mb, videoBufferBytes(streamDefault, memoryClassMb = 192))
    }

    @Test
    fun aLocalFileKeepsItsSmallerDefault() {
        assertEquals(localDefault, videoBufferBytes(localDefault, memoryClassMb = 192))
    }

    @Test
    fun aBigHeapKeepsTheDefault() {
        assertEquals(streamDefault, videoBufferBytes(streamDefault, memoryClassMb = 1024))
    }

    @Test
    fun aDefaultUnderTheFloorStaysAsItIs() {
        val audioOnly = 13_107_200 // 12.5 MB
        assertEquals(audioOnly, videoBufferBytes(audioOnly, memoryClassMb = 32))
    }

    @Test
    fun theHeapShareHasAFloor() {
        assertEquals(16 * mb, videoBufferBytes(streamDefault, memoryClassMb = 32))
    }
}

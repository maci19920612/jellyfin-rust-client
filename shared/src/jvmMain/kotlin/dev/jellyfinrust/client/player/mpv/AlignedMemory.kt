package dev.jellyfinrust.client.player.mpv

import com.sun.jna.Memory
import com.sun.jna.Pointer

/** [value] rounded up to a multiple of 64. */
fun align64(value: Int): Int = (value + 63) and 63.inv()

/**
 * Native memory whose start is aligned to 64 bytes, as mpv's software renderer prefers. [close]
 * frees it at once; otherwise the GC frees it.
 */
class AlignedMemory(val size: Long) : AutoCloseable {
    private val raw = Memory(size + ALIGNMENT)

    /** The aligned start; valid as long as this object is reachable. */
    val pointer: Pointer = run {
        val address = Pointer.nativeValue(raw)
        raw.share((ALIGNMENT - address % ALIGNMENT) % ALIGNMENT, size)
    }

    override fun close() {
        raw.close()
    }

    private companion object {
        const val ALIGNMENT = 64L
    }
}

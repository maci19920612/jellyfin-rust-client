package dev.jellyfinrust.client.playback

private const val MB = 1024 * 1024

/**
 * How many bytes of video the player may buffer ahead on a device whose app heap is [memoryClassMb]:
 * a quarter of it, at least 16 MB and at most [ceilingBytes] (the player's own default for muxed
 * streams, 144 MB, so big devices buffer as before). On a 192 MB budget tablet that is 48 MB.
 */
fun videoBufferBytes(memoryClassMb: Int, ceilingBytes: Int): Int =
    (memoryClassMb.toLong() * MB / 4).coerceIn(16L * MB, maxOf(16L * MB, ceilingBytes.toLong())).toInt()

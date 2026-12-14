package dev.jellyfinrust.client.playback

private const val MB = 1024 * 1024

/**
 * How many bytes of video the player may buffer ahead on a device whose app heap is [memoryClassMb]:
 * a sixth of it, between 16 and 64 MB. The player's own default asks for up to about 128 MB,
 * which a budget tablet with a 192 MB heap cannot give without being killed.
 */
fun videoBufferBytes(memoryClassMb: Int): Int = (memoryClassMb.toLong() * MB / 6).coerceIn(16L * MB, 64L * MB).toInt()

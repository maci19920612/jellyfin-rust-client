package dev.jellyfinrust.client.playback

private const val MB = 1024 * 1024

/**
 * How many bytes of video the player may buffer ahead: what the player would use itself
 * ([mediaDefaultBytes], which differs for a stream and a local file), but no more than a quarter of
 * the app heap ([memoryClassMb]); that share is itself at least 16 MB, so a tiny heap isn't starved,
 * but a media default below 16 MB (audio only) stays as it is. A 192 MB budget tablet buffers at most 48 MB.
 */
fun videoBufferBytes(mediaDefaultBytes: Int, memoryClassMb: Int): Int =
    minOf(mediaDefaultBytes.toLong(), maxOf(16L * MB, memoryClassMb.toLong() * MB / 4)).toInt()

package dev.jellyfinrust.client.player.mpv

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize

/** The largest rect with the video's aspect ratio that fits in the container, centred. */
fun fitInside(containerW: Int, containerH: Int, videoW: Int, videoH: Int): IntRect {
    if (containerW <= 0 || containerH <= 0 || videoW <= 0 || videoH <= 0) return IntRect.Zero
    val (w, h) = if (videoW.toLong() * containerH > videoH.toLong() * containerW) {
        containerW to (videoH.toLong() * containerW / videoW).toInt()
    } else {
        (videoW.toLong() * containerH / videoH).toInt() to containerH
    }
    val left = (containerW - w) / 2
    val top = (containerH - h) / 2
    return IntRect(left, top, left + w, top + h)
}

/**
 * The size mpv renders frames at: the on-screen size, never larger than the video itself, the
 * width rounded down to a multiple of 16 (the height follows the aspect ratio), at least 16×16.
 */
fun renderSize(fitted: IntSize, videoW: Int, videoH: Int): IntSize {
    var w = fitted.width
    var h = fitted.height
    if (videoW in 1 until w || videoH in 1 until h) {
        w = videoW
        h = videoH
    }
    if (w <= 0 || h <= 0) return IntSize(MIN_SIZE, MIN_SIZE)
    val roundedW = (w / 16 * 16).coerceAtLeast(MIN_SIZE)
    val followingH = (h.toLong() * roundedW / w).toInt().coerceAtLeast(MIN_SIZE)
    return IntSize(roundedW, followingH)
}

private const val MIN_SIZE = 16

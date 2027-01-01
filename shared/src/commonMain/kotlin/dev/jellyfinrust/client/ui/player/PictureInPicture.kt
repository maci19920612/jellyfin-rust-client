package dev.jellyfinrust.client.ui.player

/** The shape of the picture in picture window for a video of this size (0: not known): the video's own, as far as Android takes it. */
fun pipAspectRatio(videoWidth: Int, videoHeight: Int): Pair<Int, Int> = when {
    videoWidth <= 0 || videoHeight <= 0 -> 16 to 9
    videoWidth * 1000L > videoHeight * MAX_PIP_RATIO_THOUSANDTHS -> MAX_PIP_RATIO_THOUSANDTHS.toInt() to 1000
    videoHeight * 1000L > videoWidth * MAX_PIP_RATIO_THOUSANDTHS -> 1000 to MAX_PIP_RATIO_THOUSANDTHS.toInt()
    else -> videoWidth to videoHeight
}

/** Android takes shapes up to 2.39:1, upright or not, and throws at any beyond: a little less, so that rounding doesn't matter. */
private const val MAX_PIP_RATIO_THOUSANDTHS = 2389L

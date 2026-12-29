package dev.jellyfinrust.client.playback

/** How subtitles without a style of their own are drawn; colours are ARGB, null is none. */
data class SubtitleLook(val text: Int, val outline: Int, val background: Int?)

/**
 * The look for the Android player, whose own default is white text in a black box: white with a black outline, as mpv
 * draws it on the other platforms. Null when the user has set up captions in Android's settings ([ownStyle]): theirs counts.
 */
fun subtitleLook(ownStyle: Boolean): SubtitleLook? =
    if (ownStyle) null else SubtitleLook(text = 0xFFFFFFFF.toInt(), outline = 0xFF000000.toInt(), background = null)

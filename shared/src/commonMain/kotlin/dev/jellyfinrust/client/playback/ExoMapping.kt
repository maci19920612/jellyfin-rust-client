package dev.jellyfinrust.client.playback

/**
 * Pure mapping for the Android player (Media3), kept here so it runs in the JVM tests.
 * The MIME type Media3 needs for a sideloaded subtitle, from its file extension; null when the
 * format is one it can't read as text (e.g. bitmap .sup).
 */
fun subtitleMimeType(uri: String): String? =
    when (uri.substringBefore('?').substringAfterLast('.', "").lowercase()) {
        "srt" -> "application/x-subrip"
        "vtt" -> "text/vtt"
        "ass", "ssa" -> "text/x-ssa"
        else -> null
    }

/**
 * The app's status for Media3's [playbackState] (1 idle, 2 buffering, 3 ready, 4 ended).
 * [loaded] says the media has been ready once: buffering before that is still loading.
 */
fun exoStatus(playbackState: Int, playWhenReady: Boolean, opened: Boolean, loaded: Boolean = false): PlayerStatus =
    when (playbackState) {
        1 -> if (opened) PlayerStatus.Loading else PlayerStatus.Idle
        2 -> when {
            !loaded -> PlayerStatus.Loading
            playWhenReady -> PlayerStatus.Buffering
            else -> PlayerStatus.Paused
        }
        3 -> if (playWhenReady) PlayerStatus.Playing else PlayerStatus.Paused
        4 -> PlayerStatus.Ended
        else -> PlayerStatus.Idle
    }

package dev.jellyfinrust.client.player.mpv

/**
 * [mpvOptions] for the phone: decoded by the chip and drawn from where it lies. mpv draws into the
 * whole screen, so text subtitles are told to keep to the picture's size and place; they would
 * otherwise be huge in portrait and lie under the controls.
 *
 * The [simulator] has no such decoder, and its libmpv has no sound output: the silent one keeps
 * the audio tracks in use.
 *
 * It loads less ahead than the desktop: iOS ends an app that takes too much memory.
 */
fun iosMpvOptions(simulator: Boolean): List<Pair<String, String>> =
    mpvOptions(hwdec = if (simulator) "no" else "videotoolbox", aheadMiB = 64) +
        listOf("sub-scale-with-window" to "no", "sub-use-margins" to "no") +
        if (simulator) listOf("ao" to "null") else emptyList()

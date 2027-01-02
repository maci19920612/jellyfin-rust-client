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

/**
 * Whether Media3's player, set to play and ready (state 3), holds back because another app has the sound for a moment
 * ([suppressed]: its playback suppression reason is not "none"; a phone call). [exoStatus] says Playing of it, as before.
 */
fun exoWaitsForSound(playbackState: Int, playWhenReady: Boolean, suppressed: Boolean): Boolean = playbackState == 3 && playWhenReady && suppressed

/**
 * The format id Media3 gets for a sideloaded subtitle: it says which server stream the file is
 * ("ext:7"), as Media3 lists the tracks in the order they loaded, not the order they were given.
 * Without a stream index it still marks the track external.
 */
fun externalTrackId(index: Int?, position: Int): String = if (index != null) "ext:$index" else "ext:-$position"

fun isExternalTrack(formatId: String?): Boolean = formatId?.contains("ext:") == true

fun externalTrackIndex(formatId: String?): Int? = formatId?.let { EXTERNAL_ID.find(it)?.groupValues?.get(1)?.toIntOrNull() }

private val EXTERNAL_ID = Regex("""ext:(\d+)""")

/**
 * Whether a Media3 `PlaybackException` code says the device can't decode the file, so a transcode may play it:
 * the decoder couldn't start (4001), be queried (4002) or failed (4003), the format is beyond it (4004) or
 * unsupported (4005), or the container can't be read (3003).
 */
fun isDecodeFailureCode(errorCode: Int): Boolean = errorCode in 4001..4005 || errorCode == 3003

/**
 * Whether a streamed file has video that no decoder of the device takes ([videoDecodable]: one takes a track of it, be it past
 * its stated limits). Media3 then plays the sound alone and raises no error, so the player reports it as a decode failure. A
 * download is left to play as it did.
 *
 * It goes by what the decoders take and not by whether a video track is selected: none is while the app is in the background,
 * and the track lists of that time may still arrive after it.
 */
fun videoWithoutDecoder(remote: Boolean, videoTracks: Int, videoDecodable: Boolean): Boolean = remote && videoTracks > 0 && !videoDecodable

/**
 * Whether a stream keeps the Wi-Fi out of its power saving on a device of this Android version (its API level). Up to Android 13
 * that lock also holds with the screen off, and an older device may need it to play on then. From Android 14 on it holds only
 * with the screen on, where it only costs power.
 */
fun streamKeepsWifiAwake(androidApi: Int): Boolean = androidApi < 34

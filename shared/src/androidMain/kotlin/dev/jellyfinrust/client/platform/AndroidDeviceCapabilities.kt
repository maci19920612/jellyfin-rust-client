package dev.jellyfinrust.client.platform

import android.media.MediaCodecList
import dev.jellyfinrust.client.playback.AudioCodecCapability
import dev.jellyfinrust.client.playback.DeviceCapabilities
import dev.jellyfinrust.client.playback.VideoCodecCapability
import dev.jellyfinrust.client.playback.audioCodecName
import dev.jellyfinrust.client.playback.mergeVideoCapabilities
import dev.jellyfinrust.client.playback.videoCapabilityOf

/**
 * What this device plays, asked of its codecs: the video decoders' profiles, levels and sizes (every decoder, hardware or software), the audio decoders and their channels,
 * and what Media3 demuxes and renders as subtitles. Asked once, as it lists every codec.
 */
fun androidDeviceCapabilities(): DeviceCapabilities {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
    val decoderCaps = ArrayList<VideoCodecCapability>()
    val audio = LinkedHashMap<String, Int>()
    for (info in decoders) {
        for (type in info.supportedTypes) {
            val caps = try {
                info.getCapabilitiesForType(type)
            } catch (_: IllegalArgumentException) {
                continue
            }
            val video = caps.videoCapabilities
            if (video != null) {
                val levels = caps.profileLevels.map { it.profile to it.level }
                val found = videoCapabilityOf(type, levels, video.supportedWidths.upper, video.supportedHeights.upper) ?: continue
                decoderCaps += found
            } else {
                val codec = audioCodecName(type) ?: continue
                val channels = caps.audioCapabilities?.maxInputChannelCount ?: 2
                audio[codec] = maxOf(audio[codec] ?: 0, channels)
            }
        }
    }
    // Every decoder's profiles count (a software decoder may have the profile the hardware one lacks), each with its own level.
    val merged = mergeVideoCapabilities(decoderCaps)
    // Every Android device plays these without a codec of its own to list.
    for ((codec, channels) in listOf("aac" to 2, "mp3" to 2)) audio.putIfAbsent(codec, channels)
    return DeviceCapabilities(
        video = merged,
        audio = audio.map { AudioCodecCapability(it.key, it.value) },
        // What Media3's extractors read.
        containers = listOf("mp4", "m4v", "mov", "mkv", "webm", "ts"),
        // Text subtitles Media3 renders from a file next to the video.
        subtitleFormats = listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt"),
    )
}

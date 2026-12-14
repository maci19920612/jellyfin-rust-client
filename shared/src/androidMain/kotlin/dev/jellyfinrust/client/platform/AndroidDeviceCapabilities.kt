package dev.jellyfinrust.client.platform

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import dev.jellyfinrust.client.playback.AudioCodecCapability
import dev.jellyfinrust.client.playback.DeviceCapabilities
import dev.jellyfinrust.client.playback.VideoCodecCapability
import dev.jellyfinrust.client.playback.audioCodecName
import dev.jellyfinrust.client.playback.mergeVideoCapabilities
import dev.jellyfinrust.client.playback.videoCapabilityOf

/**
 * What this device plays, asked of its codecs: the video decoders' profiles, levels and sizes (hardware
 * ones; software ones only for a codec no hardware decoder has), the audio decoders and their channels,
 * and what Media3 demuxes and renders as subtitles. Asked once, as it lists every codec.
 */
fun androidDeviceCapabilities(): DeviceCapabilities {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
    val hardware = ArrayList<VideoCodecCapability>()
    val software = ArrayList<VideoCodecCapability>()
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
                (if (info.isHardware()) hardware else software) += found
            } else {
                val codec = audioCodecName(type) ?: continue
                val channels = caps.audioCapabilities?.maxInputChannelCount ?: 2
                audio[codec] = maxOf(audio[codec] ?: 0, channels)
            }
        }
    }
    val hardwareCodecs = hardware.map { it.codec }.toSet()
    val video = mergeVideoCapabilities(hardware + software.filter { it.codec !in hardwareCodecs })
    // Every Android device plays these without a codec of its own to list.
    for ((codec, channels) in listOf("aac" to 2, "mp3" to 2)) audio.putIfAbsent(codec, channels)
    return DeviceCapabilities(
        video = video,
        audio = audio.map { AudioCodecCapability(it.key, it.value) },
        // What Media3's extractors read.
        containers = listOf("mp4", "m4v", "mov", "mkv", "webm", "ts"),
        // Text subtitles Media3 renders from a file next to the video.
        subtitleFormats = listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt"),
    )
}

private fun MediaCodecInfo.isHardware(): Boolean =
    if (Build.VERSION.SDK_INT >= 29) isHardwareAccelerated else !name.startsWith("OMX.google.") && !name.startsWith("c2.android.")

package dev.jellyfinrust.client.playback

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The `DeviceProfile` a client sends with `PlaybackInfo` (upstream Jellyfin's schema): what the
 * device can play as it is. The server answers with direct play only when the file matches it,
 * and with a transcode link otherwise. Fields left null are left out of the JSON.
 */
@Serializable
data class DeviceProfile(
    @SerialName("Name") val name: String,
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Long? = null,
    @SerialName("DirectPlayProfiles") val directPlayProfiles: List<DirectPlayProfile> = emptyList(),
    @SerialName("TranscodingProfiles") val transcodingProfiles: List<TranscodingProfile> = emptyList(),
    @SerialName("CodecProfiles") val codecProfiles: List<CodecProfile> = emptyList(),
    @SerialName("SubtitleProfiles") val subtitleProfiles: List<SubtitleProfile> = emptyList(),
)

/** A container with the codecs it may hold; a null field accepts anything. Codec lists are comma separated. */
@Serializable
data class DirectPlayProfile(
    @SerialName("Type") val type: String,
    @SerialName("Container") val container: String? = null,
    @SerialName("VideoCodec") val videoCodec: String? = null,
    @SerialName("AudioCodec") val audioCodec: String? = null,
)

@Serializable
data class TranscodingProfile(
    @SerialName("Type") val type: String,
    @SerialName("Container") val container: String,
    @SerialName("Protocol") val protocol: String,
    @SerialName("VideoCodec") val videoCodec: String,
    @SerialName("AudioCodec") val audioCodec: String,
    @SerialName("Context") val context: String = "Streaming",
    @SerialName("BreakOnNonKeyFrames") val breakOnNonKeyFrames: Boolean = true,
)

/** Limits on one codec: `Type` is "Video" for a video codec and "VideoAudio" for the audio of a video. */
@Serializable
data class CodecProfile(
    @SerialName("Type") val type: String,
    @SerialName("Codec") val codec: String,
    @SerialName("Conditions") val conditions: List<ProfileCondition>,
    /** When not empty the limits hold only for files that meet these (a profile's own level). */
    @SerialName("ApplyConditions") val applyConditions: List<ProfileCondition> = emptyList(),
)

/** Not required: a property the server doesn't know of a file (its profile, say) doesn't rule the device out. */
@Serializable
data class ProfileCondition(
    @SerialName("Condition") val condition: String,
    @SerialName("Property") val property: String,
    @SerialName("Value") val value: String,
    @SerialName("IsRequired") val isRequired: Boolean = false,
)

@Serializable
data class SubtitleProfile(
    @SerialName("Format") val format: String,
    @SerialName("Method") val method: String,
)

/** One video codec as a device decodes it, with the names and numbers of Jellyfin (h264 level 41 is 4.1, hevc 120 is 4.0). */
data class VideoCodecCapability(
    /** `h264`, `hevc`, `vp8`, `vp9`, `av1` or `mpeg4`. */
    val codec: String,
    /** Jellyfin's profile names, lower case: `high`, `main 10`, `profile 2`. */
    val profiles: Set<String>,
    val maxLevel: Int?,
    val maxWidth: Int,
    val maxHeight: Int,
    /** 10 bit even when no profile name says so (AV1's Main profile). */
    val tenBit: Boolean = false,
    /** The best level each profile reaches, over every decoder that has the profile: one decoder's level is not another's profile. Empty when unknown. */
    val profileLevels: Map<String, Int> = emptyMap(),
    /** A hardware decoder: only these set the size bound (a software one is slow at what it nominally handles, and its limits are huge). */
    val hardware: Boolean = true,
    /**
     * The picture a transcode is scaled to: the widest the decoder takes and the height it has at that width (about 1088 for 1080p hardware).
     * [maxWidth] and [maxHeight] are the decoder's orientation-free bounds, which a direct play is held to (a portrait 1080 x 1920 picture fits 1920 x 1920).
     */
    val transcodeWidth: Int = maxWidth,
    val transcodeHeight: Int = maxHeight,
) {
    val maxBitDepth: Int get() = if (tenBit || profiles.any { it in TEN_BIT_PROFILES }) 10 else 8
}

private val TEN_BIT_PROFILES = setOf("main 10", "high 10", "high 10 intra", "profile 2", "profile 3")

data class AudioCodecCapability(val codec: String, val maxChannels: Int)

/** What a device can play, gathered per platform and turned into a [DeviceProfile] by [buildDeviceProfile]. */
data class DeviceCapabilities(
    val video: List<VideoCodecCapability>,
    val audio: List<AudioCodecCapability>,
    /** Containers the player demuxes, by Jellyfin's names (`mp4`, `mkv`, `ts`). */
    val containers: List<String>,
    /** Text subtitle formats the player renders from a file. */
    val subtitleFormats: List<String>,
    /** The player takes any container and codec (mpv): the profile names none. */
    val permissive: Boolean = false,
) {
    companion object {
        private val TEXT_SUBTITLES = listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt")

        /** mpv plays nearly everything. */
        val Permissive = DeviceCapabilities(emptyList(), emptyList(), emptyList(), TEXT_SUBTITLES, permissive = true)

        /** What any device is taken to play when it can't be asked: H.264 and AAC in the common containers. */
        val Baseline = DeviceCapabilities(
            video = listOf(VideoCodecCapability("h264", setOf("baseline", "main", "high"), 41, 1920, 1088)),
            audio = listOf(AudioCodecCapability("aac", 2), AudioCodecCapability("mp3", 2)),
            containers = listOf("mp4", "m4v", "mov", "ts"),
            subtitleFormats = TEXT_SUBTITLES,
        )
    }
}

private const val CONTAINERS_WITH_ANY_CODEC = "webm"
private val WEBM_VIDEO = setOf("vp8", "vp9", "av1")
private val WEBM_AUDIO = setOf("opus", "vorbis")

fun buildDeviceProfile(caps: DeviceCapabilities, name: String, maxStreamingBitrate: Long?): DeviceProfile {
    val subtitles = caps.subtitleFormats.map { SubtitleProfile(it, "External") }
    if (caps.permissive) {
        return DeviceProfile(
            name = name,
            maxStreamingBitrate = maxStreamingBitrate,
            directPlayProfiles = listOf(DirectPlayProfile("Video"), DirectPlayProfile("Audio")),
            transcodingProfiles = listOf(hlsProfile()),
            subtitleProfiles = subtitles,
        )
    }
    val videoCodecs = caps.video.map { it.codec }
    val audioCodecs = caps.audio.map { it.codec }
    val direct = buildList {
        val others = caps.containers.filter { it != CONTAINERS_WITH_ANY_CODEC }
        if (others.isNotEmpty() && videoCodecs.isNotEmpty()) {
            add(DirectPlayProfile("Video", others.joinToString(","), videoCodecs.joinToString(","), audioCodecs.joinToString(",").ifEmpty { null }))
        }
        if (CONTAINERS_WITH_ANY_CODEC in caps.containers) {
            val v = videoCodecs.filter { it in WEBM_VIDEO }
            if (v.isNotEmpty()) {
                add(DirectPlayProfile("Video", CONTAINERS_WITH_ANY_CODEC, v.joinToString(","), audioCodecs.filter { it in WEBM_AUDIO }.joinToString(",").ifEmpty { null }))
            }
        }
        val music = audioCodecs.filter { it in MUSIC_CODECS }
        if (music.isNotEmpty()) add(DirectPlayProfile("Audio", null, null, music.joinToString(",")))
    }
    val codecProfiles = caps.video.flatMap { v ->
        // Each profile with the level it was found with, so a software decoder's Main 10 does not lend its level to a hardware Main.
        if (v.profileLevels.isNotEmpty()) return@flatMap listOf(
            // For every file: a profile the device lacks meets this and fails it (the per-profile ones below only apply to the profiles it has).
            CodecProfile(
                "Video", v.codec,
                buildList {
                    if (v.profiles.isNotEmpty()) add(ProfileCondition("EqualsAny", "VideoProfile", v.profiles.sorted().joinToString("|")))
                    add(ProfileCondition("LessThanEqual", "Width", v.maxWidth.toString()))
                    add(ProfileCondition("LessThanEqual", "Height", v.maxHeight.toString()))
                },
            ),
        ) + v.profiles.sorted().map { profile ->
            val depth = if (v.tenBit || profile in TEN_BIT_PROFILES) 10 else 8
            CodecProfile(
                "Video", v.codec,
                buildList {
                    v.profileLevels[profile]?.let { add(ProfileCondition("LessThanEqual", "VideoLevel", it.toString())) }
                    add(ProfileCondition("LessThanEqual", "Width", v.maxWidth.toString()))
                    add(ProfileCondition("LessThanEqual", "Height", v.maxHeight.toString()))
                    add(ProfileCondition("LessThanEqual", "VideoBitDepth", depth.toString()))
                },
                applyConditions = listOf(ProfileCondition("Equals", "VideoProfile", profile)),
            )
        }
        listOf(CodecProfile("Video", v.codec, buildList {
            if (v.profiles.isNotEmpty()) add(ProfileCondition("EqualsAny", "VideoProfile", v.profiles.sorted().joinToString("|")))
            v.maxLevel?.let { add(ProfileCondition("LessThanEqual", "VideoLevel", it.toString())) }
            add(ProfileCondition("LessThanEqual", "Width", v.maxWidth.toString()))
            add(ProfileCondition("LessThanEqual", "Height", v.maxHeight.toString()))
            add(ProfileCondition("LessThanEqual", "VideoBitDepth", v.maxBitDepth.toString()))
        }))
    } + caps.audio.map { CodecProfile("VideoAudio", it.codec, listOf(ProfileCondition("LessThanEqual", "AudioChannels", it.maxChannels.toString()))) }
    return DeviceProfile(
        name = name,
        maxStreamingBitrate = maxStreamingBitrate,
        directPlayProfiles = direct,
        transcodingProfiles = listOf(hlsProfile()),
        codecProfiles = codecProfiles,
        subtitleProfiles = subtitles,
    )
}

private val MUSIC_CODECS = setOf("aac", "mp3", "opus", "vorbis", "flac")

/** The server's transcode: HLS of H.264 and AAC, which every player here plays. */
private fun hlsProfile() =
    TranscodingProfile("Video", "ts", "hls", "h264", "aac")

// --- Android's codec tables, as plain numbers so the mapping runs in the JVM tests.

/**
 * A video decoder's capability from its mime type and (profile, level) pairs, which are
 * `MediaCodecInfo.CodecProfileLevel`'s constants; null for a mime type that isn't a video codec the server knows.
 */
fun videoCapabilityOf(mime: String, profileLevels: List<Pair<Int, Int>>, maxWidth: Int, maxHeight: Int, hardware: Boolean = true, landscapeHeight: Int = maxHeight): VideoCodecCapability? {
    val codec = when (mime.lowercase()) {
        "video/avc" -> "h264"
        "video/hevc" -> "hevc"
        "video/x-vnd.on2.vp8" -> "vp8"
        "video/x-vnd.on2.vp9" -> "vp9"
        "video/av01" -> "av1"
        "video/mp4v-es" -> "mpeg4"
        else -> return null
    }
    val profiles = profileLevels.mapNotNull { (profile, _) -> profileName(codec, profile) }.toSet()
    val tenBit = codec == "av1" && profileLevels.any { (p, _) -> p == 2 || p == 0x1000 || p == 0x2000 }
    val level = profileLevels.mapNotNull { (_, level) -> levelNumber(codec, level) }.maxOrNull()
    val perProfile = HashMap<String, Int>()
    for ((profile, raw) in profileLevels) {
        val name = profileName(codec, profile) ?: continue
        val number = levelNumber(codec, raw) ?: continue
        perProfile[name] = maxOf(perProfile[name] ?: 0, number)
    }
    return VideoCodecCapability(codec, profiles, level, maxWidth, maxHeight, tenBit, perProfile, hardware, maxWidth, minOf(landscapeHeight, maxHeight))
}

private fun profileName(codec: String, profile: Int): String? = when (codec) {
    "h264" -> when (profile) {
        0x1 -> "baseline"
        0x2 -> "main"
        0x4 -> "extended"
        0x8 -> "high"
        0x10 -> "high 10"
        0x20 -> "high 4:2:2"
        0x40 -> "high 4:4:4 predictive"
        0x10000 -> "constrained baseline"
        0x80000 -> "constrained high"
        else -> null
    }
    "hevc" -> when (profile) {
        0x1, 0x4 -> "main"
        0x2, 0x1000, 0x2000 -> "main 10"
        else -> null
    }
    "vp9" -> when (profile) {
        0x1 -> "profile 0"
        0x2 -> "profile 1"
        0x4, 0x1000, 0x4000 -> "profile 2"
        0x8, 0x2000, 0x8000 -> "profile 3"
        else -> null
    }
    "av1" -> "main"
    else -> null
}

private val AVC_LEVELS = intArrayOf(10, 9, 11, 12, 13, 20, 21, 22, 30, 31, 32, 40, 41, 42, 50, 51, 52, 60, 61, 62)
private val HEVC_LEVELS = intArrayOf(30, 60, 63, 90, 93, 120, 123, 150, 153, 156, 180, 183, 186)

/** Jellyfin's level number of a `CodecProfileLevel.level` bit mask: the highest bit set. */
private fun levelNumber(codec: String, level: Int): Int? {
    if (level <= 0) return null
    val bit = 31 - level.countLeadingZeroBits()
    return when (codec) {
        "h264" -> AVC_LEVELS.getOrNull(bit)
        "hevc" -> HEVC_LEVELS.getOrNull(bit / 2) // a main and a high tier bit per level
        else -> null
    }
}

/**
 * Whether a decoder is hardware: the system's own answer ([flag], from API 29) when there is one, else its name: the software ones are
 * Google's (`OMX.google.`, `c2.android.`) and the vendors' software or FFmpeg ones (`.sw.`, `swvdec`, `OMX.ffmpeg.`).
 */
fun isHardwareDecoder(name: String, flag: Boolean?): Boolean {
    flag?.let { return it }
    val n = name.lowercase()
    return !(n.startsWith("omx.google.") || n.startsWith("c2.android.") || ".sw." in n || "swvdec" in n || n.startsWith("omx.ffmpeg."))
}

/** One entry per codec, in order of first appearance: the union of the profiles and the best level and size of every decoder. */
fun mergeVideoCapabilities(all: List<VideoCodecCapability>): List<VideoCodecCapability> =
    all.groupBy { it.codec }.map { (codec, list) ->
        VideoCodecCapability(
            codec = codec,
            profiles = list.flatMapTo(LinkedHashSet()) { it.profiles },
            maxLevel = list.mapNotNull { it.maxLevel }.maxOrNull(),
            // The size the hardware decodes; a codec with no hardware decoder has the software one's.
            maxWidth = (list.filter { it.hardware }.ifEmpty { list }).maxOf { it.maxWidth },
            maxHeight = (list.filter { it.hardware }.ifEmpty { list }).maxOf { it.maxHeight },
            transcodeWidth = (list.filter { it.hardware }.ifEmpty { list }).maxOf { it.transcodeWidth },
            transcodeHeight = (list.filter { it.hardware }.ifEmpty { list }).maxOf { it.transcodeHeight },
            tenBit = list.any { it.tenBit },
            hardware = list.any { it.hardware },
            profileLevels = buildMap { for (c in list) for ((p, l) in c.profileLevels) put(p, maxOf(this[p] ?: 0, l)) },
        )
    }

/** Jellyfin's name of an audio decoder's mime type, or null for one the server doesn't name. */
fun audioCodecName(mime: String): String? = when (mime.lowercase()) {
    "audio/mp4a-latm" -> "aac"
    "audio/mpeg" -> "mp3"
    "audio/ac3" -> "ac3"
    "audio/eac3" -> "eac3"
    "audio/opus" -> "opus"
    "audio/vorbis" -> "vorbis"
    "audio/flac" -> "flac"
    else -> null
}

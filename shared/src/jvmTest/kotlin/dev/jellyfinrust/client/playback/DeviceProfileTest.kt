package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceProfileTest {
    private val phone = DeviceCapabilities(
        video = listOf(
            VideoCodecCapability("h264", profiles = setOf("baseline", "main", "high"), maxLevel = 41, maxWidth = 1920, maxHeight = 1088),
            VideoCodecCapability("hevc", profiles = setOf("main"), maxLevel = 120, maxWidth = 1920, maxHeight = 1088),
            VideoCodecCapability("vp9", profiles = setOf("profile 0"), maxLevel = null, maxWidth = 1920, maxHeight = 1088),
        ),
        audio = listOf(AudioCodecCapability("aac", 8), AudioCodecCapability("mp3", 2), AudioCodecCapability("opus", 2), AudioCodecCapability("vorbis", 2)),
        containers = listOf("mp4", "m4v", "mov", "mkv", "webm", "ts"),
        subtitleFormats = listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt"),
    )

    private fun profile(caps: DeviceCapabilities = phone, maxBitrate: Long? = 20_000_000) = buildDeviceProfile(caps, "Tablet", maxBitrate)

    @Test
    fun theProfileListsOnlyTheCodecsTheDeviceDecodes() {
        val video = profile().directPlayProfiles.first { it.container?.contains("mkv") == true }
        assertEquals("h264,hevc,vp9", video.videoCodec)
        assertEquals("aac,mp3,opus,vorbis", video.audioCodec)
        assertEquals("Video", video.type)
    }

    @Test
    fun aCodecTheDeviceCannotDecodeIsLeftOut() {
        val noHevc = phone.copy(video = phone.video.filter { it.codec != "hevc" })
        assertEquals("h264,vp9", profile(noHevc).directPlayProfiles.first { it.type == "Video" }.videoCodec)
    }

    @Test
    fun webmOnlyCarriesTheCodecsWebmAllows() {
        val webm = profile().directPlayProfiles.single { it.container == "webm" }
        assertEquals("vp9", webm.videoCodec)
        assertEquals("opus,vorbis", webm.audioCodec)
    }

    @Test
    fun theTranscodeProfileIsHlsOfH264AndAac() {
        val t = profile().transcodingProfiles.single { it.type == "Video" }
        assertEquals("hls", t.protocol)
        assertEquals("ts", t.container)
        assertEquals("h264", t.videoCodec)
        assertEquals("aac", t.audioCodec)
    }

    @Test
    fun codecProfilesLimitProfileLevelAndSize() {
        val hevc = profile().codecProfiles.single { it.codec == "hevc" && it.type == "Video" }
        fun condition(property: String) = hevc.conditions.single { it.property == property }
        assertEquals("EqualsAny", condition("VideoProfile").condition)
        assertEquals("main", condition("VideoProfile").value)
        assertEquals("LessThanEqual", condition("VideoLevel").condition)
        assertEquals("120", condition("VideoLevel").value)
        assertEquals("1920", condition("Width").value)
        assertEquals("1088", condition("Height").value)
        assertEquals("8", condition("VideoBitDepth").value)
        assertTrue(hevc.conditions.none { it.isRequired })
    }

    @Test
    fun aDeviceWithMain10AllowsTenBitAndTheMain10Profile() {
        val main10 = phone.copy(video = listOf(VideoCodecCapability("hevc", profiles = setOf("main", "main 10"), maxLevel = 153, maxWidth = 3840, maxHeight = 2160)))
        val hevc = profile(main10).codecProfiles.single { it.codec == "hevc" }
        assertEquals("main|main 10", hevc.conditions.single { it.property == "VideoProfile" }.value)
        assertEquals("10", hevc.conditions.single { it.property == "VideoBitDepth" }.value)
    }

    @Test
    fun audioChannelsAreLimitedPerCodec() {
        val aac = profile().codecProfiles.single { it.codec == "aac" && it.type == "VideoAudio" }
        assertEquals("8", aac.conditions.single().value)
        assertEquals("AudioChannels", aac.conditions.single().property)
    }

    @Test
    fun theSecondaryAudioConditionStopsDirectPlayOfAnotherTrack() {
        // The device's player switches tracks itself, but a track other than the default can only be asked from a transcode.
        val secondary = profile().codecProfiles.flatMap { it.conditions }.any { it.property == "IsSecondaryAudio" }
        assertFalse(secondary)
    }

    @Test
    fun subtitlesAreDeliveredAsExternalFiles() {
        val methods = profile().subtitleProfiles.associate { it.format to it.method }
        assertEquals("External", methods["srt"])
        assertEquals("External", methods["vtt"])
        assertEquals("External", methods["ass"])
        assertEquals(6, methods.size)
    }

    @Test
    fun theBitrateLimitIsTheProfilesAndAbsentWhenUnknown() {
        assertEquals(20_000_000L, profile().maxStreamingBitrate)
        assertNull(profile(maxBitrate = null).maxStreamingBitrate)
    }

    @Test
    fun aPermissiveDeviceNamesNoContainerOrCodec() {
        val p = buildDeviceProfile(DeviceCapabilities.Permissive, "Desktop", null)
        val video = p.directPlayProfiles.single { it.type == "Video" }
        assertNull(video.container)
        assertNull(video.videoCodec)
        assertNull(video.audioCodec)
        assertTrue(p.codecProfiles.isEmpty())
    }

    @Test
    fun theJsonIsWhatTheServersReadAndOmitsNulls() {
        val json = ApiJson.parseToJsonElement(ApiJson.encodeToString(DeviceProfile.serializer(), profile())).jsonObject
        assertEquals("Tablet", json["Name"]?.jsonPrimitive?.content)
        val first = json["DirectPlayProfiles"]!!.jsonArray.first().jsonObject
        assertTrue("Container" in first && "VideoCodec" in first && "AudioCodec" in first && "Type" in first)
        val permissive = ApiJson.parseToJsonElement(ApiJson.encodeToString(DeviceProfile.serializer(), buildDeviceProfile(DeviceCapabilities.Permissive, "D", null))).jsonObject
        assertFalse("Container" in permissive["DirectPlayProfiles"]!!.jsonArray.first().jsonObject)
        assertFalse("MaxStreamingBitrate" in permissive)
    }

    @Test
    fun androidCodecsMapToTheProfileNamesAndLevelsOfJellyfin() {
        // MediaCodecInfo constants: AVCProfileHigh=8, AVCLevel41=4096, AVCProfileConstrainedBaseline=65536.
        val avc = videoCapabilityOf(
            "video/avc", listOf(8 to 4096, 65536 to 512, 8 to 2048), 1920, 1088,
        )!!
        assertEquals("h264", avc.codec)
        assertEquals(setOf("high", "constrained baseline"), avc.profiles)
        assertEquals(41, avc.maxLevel)
        // HEVCProfileMain=1, Main10=2, HEVCMainTierLevel41=4096, Level51=65536 (main tier), High-tier 5.1 = 131072.
        val hevc = videoCapabilityOf("video/hevc", listOf(1 to 4096, 2 to 65536, 2 to 131072), 3840, 2160)!!
        assertEquals("hevc", hevc.codec)
        assertEquals(setOf("main", "main 10"), hevc.profiles)
        assertEquals(153, hevc.maxLevel)
        // Profile 1 and 2 are the 8 and 10 bit profiles of VP9 (VP9Profile0=1, Profile2=4); it has no levels here.
        val vp9 = videoCapabilityOf("video/x-vnd.on2.vp9", listOf(1 to 0, 4 to 0), 1920, 1080)!!
        assertEquals(setOf("profile 0", "profile 2"), vp9.profiles)
        assertNull(videoCapabilityOf("video/something", emptyList(), 1, 1))
    }

    @Test
    fun capabilitiesOfSeveralDecodersForOneCodecAreMerged() {
        val merged = mergeVideoCapabilities(
            listOf(
                VideoCodecCapability("hevc", setOf("main"), 120, 1920, 1088),
                VideoCodecCapability("hevc", setOf("main", "main 10"), 150, 3840, 2160),
                VideoCodecCapability("h264", setOf("high"), 41, 1920, 1088),
            ),
        )
        assertEquals(listOf("hevc", "h264"), merged.map { it.codec })
        val hevc = merged.first()
        assertEquals(setOf("main", "main 10"), hevc.profiles)
        assertEquals(150, hevc.maxLevel)
        assertEquals(3840, hevc.maxWidth)
    }

    @Test
    fun audioMimeTypesMapToTheNamesOfJellyfin() {
        assertEquals("aac", audioCodecName("audio/mp4a-latm"))
        assertEquals("eac3", audioCodecName("audio/eac3"))
        assertEquals("ac3", audioCodecName("audio/ac3"))
        assertEquals("mp3", audioCodecName("audio/mpeg"))
        assertEquals("opus", audioCodecName("audio/opus"))
        assertEquals("vorbis", audioCodecName("audio/vorbis"))
        assertEquals("flac", audioCodecName("audio/flac"))
        assertNull(audioCodecName("audio/raw"))
    }

    @Test
    fun aSoftwareDecodersProfilesAreKeptAndEachProfileKeepsItsOwnLevel() {
        // The hardware HEVC decoder has Main to level 4.1 (HEVCMainTierLevel41=4096); the software one Main 10 to level 3.1 (Level31=256).
        val hardware = videoCapabilityOf("video/hevc", listOf(1 to 4096), 1920, 1088)!!
        val software = videoCapabilityOf("video/hevc", listOf(2 to 256), 1920, 1088)!!
        val vp9Hardware = videoCapabilityOf("video/x-vnd.on2.vp9", listOf(1 to 0), 3840, 2160)!!
        val vp9Software = videoCapabilityOf("video/x-vnd.on2.vp9", listOf(4 to 0), 1920, 1080)!!
        val merged = mergeVideoCapabilities(listOf(hardware, software, vp9Hardware, vp9Software))
        val hevc = merged.single { it.codec == "hevc" }
        assertEquals(setOf("main", "main 10"), hevc.profiles)
        assertEquals(mapOf("main" to 123, "main 10" to 93), hevc.profileLevels)
        assertEquals(setOf("profile 0", "profile 2"), merged.single { it.codec == "vp9" }.profiles)

        val profile = buildDeviceProfile(phone.copy(video = merged), "T", null)
        val hevcProfiles = profile.codecProfiles.filter { it.codec == "hevc" && it.applyConditions.isNotEmpty() }
        fun levelOf(p: String) = hevcProfiles.single { it.applyConditions.single().value == p }.conditions.single { it.property == "VideoLevel" }.value
        assertEquals("123", levelOf("main")) // not the 10-bit profile's level, and not the best level of any
        assertEquals("93", levelOf("main 10"))
        assertEquals("10", hevcProfiles.single { it.applyConditions.single().value == "main 10" }.conditions.single { it.property == "VideoBitDepth" }.value)
        assertEquals("8", hevcProfiles.single { it.applyConditions.single().value == "main" }.conditions.single { it.property == "VideoBitDepth" }.value)
    }

    @Test
    fun aCodecWithPerProfileLevelsStillWhitelistsItsProfilesForEveryFile() {
        // Upstream only applies a CodecProfile whose ApplyConditions match: a profile the device lacks must meet an unconditional EqualsAny.
        val hevc = videoCapabilityOf("video/hevc", listOf(1 to 4096), 1920, 1088)!!
        val h264 = videoCapabilityOf("video/avc", listOf(8 to 4096), 1920, 1088)!!
        val profile = buildDeviceProfile(phone.copy(video = listOf(hevc, h264)), "T", null)
        for ((codec, names) in listOf("hevc" to "main", "h264" to "high")) {
            val open = profile.codecProfiles.single { it.codec == codec && it.type == "Video" && it.applyConditions.isEmpty() }
            assertEquals(names, open.conditions.single { it.property == "VideoProfile" }.value)
            assertEquals("EqualsAny", open.conditions.single { it.property == "VideoProfile" }.condition)
            assertEquals("1920", open.conditions.single { it.property == "Width" }.value)
            assertEquals("1088", open.conditions.single { it.property == "Height" }.value)
            assertEquals(1, profile.codecProfiles.count { it.codec == codec && it.applyConditions.isNotEmpty() })
        }
    }

    @Test
    fun theSizeBoundComesFromTheHardwareDecodersAndASoftwareOneOnlyAddsProfiles() {
        val hardware = videoCapabilityOf("video/avc", listOf(8 to 4096), 1920, 1088, hardware = true)!!
        val software = videoCapabilityOf("video/avc", listOf(2 to 512), 4080, 4080, hardware = false)!!
        val merged = mergeVideoCapabilities(listOf(hardware, software)).single()
        assertEquals(1920, merged.maxWidth)
        assertEquals(1088, merged.maxHeight)
        assertEquals(setOf("high", "main"), merged.profiles) // the software decoder's profile is still there
        // With no hardware decoder for a codec, the software one's size is what there is.
        val only = mergeVideoCapabilities(listOf(videoCapabilityOf("video/hevc", listOf(1 to 4096), 4080, 4080, hardware = false)!!)).single()
        assertEquals(4080, only.maxWidth)
    }

    @Test
    fun directPlayKeepsTheOrientationFreeBoundWhileATranscodeUsesTheLandscapeOne() {
        // A decoder that says 1920 x 1920 takes a portrait 1080 x 1920 picture: the profile must not turn it away; a transcode is bounded by 1920 x 1088.
        val hw = videoCapabilityOf("video/avc", listOf(8 to 4096), 1920, 1920, hardware = true, landscapeHeight = 1088)!!
        val sw = videoCapabilityOf("video/avc", listOf(2 to 512), 4080, 4080, hardware = false, landscapeHeight = 4080)!!
        val merged = mergeVideoCapabilities(listOf(hw, sw)).single()
        assertEquals(1920 to 1920, merged.maxWidth to merged.maxHeight)
        assertEquals(1920 to 1088, merged.transcodeWidth to merged.transcodeHeight)
        val open = buildDeviceProfile(phone.copy(video = listOf(merged)), "T", null).codecProfiles.single { it.codec == "h264" && it.applyConditions.isEmpty() }
        assertEquals("1920", open.conditions.single { it.property == "Height" }.value)
        // With no hardware decoder for the codec the software one's size is what there is, for both.
        val only = mergeVideoCapabilities(listOf(sw)).single()
        assertEquals(4080 to 4080, only.transcodeWidth to only.transcodeHeight)
    }

    @Test
    fun softwareDecodersAreRecognisedByNameWhereTheSystemDoesNotSay() {
        assertEquals(true, isHardwareDecoder("OMX.MTK.VIDEO.DECODER.HEVC", flag = null))
        assertEquals(true, isHardwareDecoder("c2.qti.avc.decoder", flag = null))
        for (name in listOf("OMX.google.h264.decoder", "c2.android.avc.decoder", "c2.sw.hevc.decoder", "OMX.sw.vdec", "OMX.qcom.swvdec", "OMX.ffmpeg.h264.decoder")) {
            assertEquals(false, isHardwareDecoder(name, flag = null), name)
        }
        assertEquals(true, isHardwareDecoder("c2.google.av1.decoder", null)) // Pixel Tensor's is hardware
        // The system's own answer wins on the releases that have one.
        assertEquals(true, isHardwareDecoder("c2.android.avc.decoder", flag = true))
        assertEquals(false, isHardwareDecoder("OMX.MTK.VIDEO.DECODER.AVC", flag = false))
    }
}

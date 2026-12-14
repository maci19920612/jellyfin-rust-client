package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.api.PlaybackInfoRequest
import dev.jellyfinrust.client.api.PlaybackInfoResponse
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.testSession
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the resolver plays from the answers of PlaybackInfo (real answers of rust-impl, ids shortened). */
class PlaybackNegotiationTest {
    private val streams = listOf(
        MediaStream(0, "Video", "hevc"),
        MediaStream(1, "Audio", "eac3", "eng", isDefault = false, channels = 6),
        MediaStream(2, "Audio", "aac", "hun", isDefault = true, channels = 2),
        MediaStream(3, "Subtitle", "subrip", "eng", "English (embedded)"),
        MediaStream(4, "Subtitle", "hdmv_pgs_subtitle", "eng", "PGS"),
        MediaStream(5, "Subtitle", "srt", "eng", displayTitle = "ENG (srt)", isExternal = true),
    )
    private val item = movie("m1").copy(mediaSources = listOf(MediaSourceInfo("ms1", "matroska", mediaStreams = streams)))
    private val itemSource = ItemSource { item }

    private fun answer(json: String): PlaybackInfoResponse = ApiJson.decodeFromString(PlaybackInfoResponse.serializer(), json)

    private val directPlay = answer(
        """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":true,"SupportsDirectStream":true,"SupportsTranscoding":true,
            "DirectStreamUrl":"/Videos/m1/stream?static=true",
            "TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps1&stream_token=st1.abc"}],"PlaySessionId":"ps1"}""",
    )
    private val transcodeOnly = answer(
        """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"SupportsTranscoding":true,
            "DirectStreamUrl":"/Videos/m1/stream?static=true",
            "TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps2&stream_token=st1.abc&AudioStreamIndex=2&VideoBitrate=6000000",
            "TranscodingSubProtocol":"hls"}],"PlaySessionId":"ps2"}""",
    )

    private val asked = mutableListOf<PlaybackInfoRequest>()

    private fun resolver(
        reply: suspend (PlaybackInfoRequest) -> PlaybackInfoResponse,
        session: dev.jellyfinrust.client.data.Session = testSession,
        prefs: SubtitlePrefs = SubtitlePrefs(),
    ) =
        PlaybackSourceResolver(
            itemSource, { session }, subtitlePrefs = { prefs },
            negotiation = PlaybackNegotiation(
                playbackInfo = { _, request -> asked += request; reply(request) },
                bitrateLimit = { 20_000_000 },
                profile = { limit -> DeviceProfile("Test", limit) },
            ),
        )

    @Test
    fun aFileTheDeviceCanPlayDirectPlaysTheOriginal() = runTest {
        val r = resolver({ directPlay }).resolve("m1")
        assertEquals(PlaybackSource.Remote("http://h/Videos/m1/stream?static=true&mediaSourceId=ms1&ApiKey=tok"), r.source)
        assertEquals(PlayMethod.DirectPlay, r.playMethod)
        assertEquals("ps1", r.playSessionId)
        assertEquals(streams, r.streams) // nothing is moved to files: the player has the tracks itself
    }

    @Test
    fun theRequestCarriesTheProfileTheBitrateAndTheDefaultAudio() = runTest {
        resolver({ directPlay }).resolve("m1")
        val sent = asked.single()
        assertEquals(DeviceProfile("Test", 20_000_000), sent.deviceProfile)
        assertEquals(20_000_000L, sent.maxStreamingBitrate)
        assertEquals(2, sent.audioStreamIndex) // the file's default track, not the first
        assertEquals("ms1", sent.mediaSourceId)
        assertNull(sent.enableDirectPlay)
        assertNull(sent.allowVideoStreamCopy)
    }

    @Test
    fun aFileTheDeviceCannotPlayIsPlayedThroughTheServersTranscode() = runTest {
        val r = resolver({ transcodeOnly }).resolve("m1")
        // The link carries a token for this item alone: no ApiKey is added.
        assertEquals(
            PlaybackSource.Remote("http://h/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps2&stream_token=st1.abc&AudioStreamIndex=2&VideoBitrate=6000000"),
            r.source,
        )
        assertEquals(PlayMethod.Transcode, r.playMethod)
        assertEquals("ps2", r.playSessionId)
        assertEquals(2, r.audioStreamIndex)
    }

    private fun sized(reply: PlaybackInfoResponse, size: Pair<Int, Int>?, picture: Pair<Int, Int>? = 3840 to 2160, rotation: Int? = null): PlaybackSourceResolver {
        val video = MediaStream(0, "Video", "hevc", width = picture?.first, height = picture?.second, rotation = rotation)
        val source = ItemSource { item.copy(mediaSources = listOf(MediaSourceInfo("ms1", "matroska", mediaStreams = listOf(video) + streams.drop(1)))) }
        return PlaybackSourceResolver(
            source, { testSession },
            negotiation = PlaybackNegotiation({ _, _ -> reply }, { 20_000_000 }, { DeviceProfile("Test", it) }, maxVideoSize = { size }),
        )
    }

    @Test
    fun aTranscodeOfAPictureLargerThanTheDeviceDecodesIsScaledDown() = runTest {
        val r = sized(transcodeOnly, 1920 to 1088).resolve("m1")
        assertTrue((r.source as PlaybackSource.Remote).url.endsWith("&MaxWidth=1920&MaxHeight=1080"), r.source.toString()) // 16:9 in 1920 x 1088 is 1920 x 1080
        // A link that already says it is left alone; so is a device with no limit, and a direct play.
        val own = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/m1/master.m3u8?stream_token=t&maxWidth=1280&MaxHeight=720"}],"PlaySessionId":"p"}""")
        assertEquals("http://h/Videos/m1/master.m3u8?stream_token=t&maxWidth=1280&MaxHeight=720", (sized(own, 1920 to 1088).resolve("m1").source as PlaybackSource.Remote).url)
        assertTrue("MaxWidth" !in (sized(transcodeOnly, null).resolve("m1").source as PlaybackSource.Remote).url)
        assertTrue("MaxWidth" !in (sized(directPlay, 1920 to 1088).resolve("m1").source as PlaybackSource.Remote).url)
    }

    @Test
    fun aLinkThatAsksForMoreThanTheDeviceDecodesIsBroughtDownToItAndOneThatAsksForLessIsKept() = runTest {
        // Upstream Jellyfin copies the profile's orientation-free 1920 x 1920 into the link: a 4:3 2880 x 2160 would become 1920 x 1440.
        val upstream = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/m1/master.m3u8?stream_token=t&MaxWidth=1920&maxHeight=1920"}],"PlaySessionId":"p"}""")
        val url = (sized(upstream, 1920 to 1088, 2880 to 2160).resolve("m1").source as PlaybackSource.Remote).url
        assertEquals("http://h/Videos/m1/master.m3u8?stream_token=t&MaxWidth=1920&maxHeight=1088", url)
        // One that already asks for a smaller picture stays; a missing side is added.
        val half = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/m1/master.m3u8?stream_token=t&MaxHeight=720"}],"PlaySessionId":"p"}""")
        assertEquals("http://h/Videos/m1/master.m3u8?stream_token=t&MaxHeight=720&MaxWidth=1920", (sized(half, 1920 to 1088, 2880 to 2160).resolve("m1").source as PlaybackSource.Remote).url)
    }

    @Test
    fun aPortraitPictureIsScaledToTheBoundTurnedRoundNotToTheLandscapeOne() = runTest {
        // 2160 x 3840 at 1920 x 1088 would come out 612 x 1088: turned round the bound is 1088 x 1920, and the server (which scales by height) gives 1080 x 1920.
        val upstream = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/m1/master.m3u8?stream_token=t&MaxWidth=1920&MaxHeight=1920"}],"PlaySessionId":"p"}""")
        assertEquals("http://h/Videos/m1/master.m3u8?stream_token=t&MaxWidth=1088&MaxHeight=1920", (sized(upstream, 1920 to 1088, 2160 to 3840).resolve("m1").source as PlaybackSource.Remote).url)
        assertTrue((sized(transcodeOnly, 1920 to 1088, 2160 to 3840).resolve("m1").source as PlaybackSource.Remote).url.endsWith("&MaxWidth=1088&MaxHeight=1920"))
        // A landscape picture is fitted into the bound too: rust-impl scales by height only, so 3840 x 2160 at MaxHeight 1088 would come out 1934 wide.
        assertTrue((sized(transcodeOnly, 1920 to 1088, 3840 to 2160).resolve("m1").source as PlaybackSource.Remote).url.endsWith("&MaxWidth=1920&MaxHeight=1080"))
    }

    private suspend fun urlOf(picture: Pair<Int, Int>, rotation: Int? = null, size: Pair<Int, Int> = 1920 to 1088) =
        (sized(transcodeOnly, size, picture, rotation).resolve("m1").source as PlaybackSource.Remote).url

    @Test
    fun aPictureIsFittedIntoTheBoundKeepingItsShapeSoTheServersHeightOnlyScalingLandsInside() = runTest {
        // Portrait wider than 9:16: 2880 x 3840 at MaxHeight 1920 would come out 1440 wide; fitted into 1088 x 1920 it is 1088 x 1450.
        assertTrue(urlOf(2880 to 3840).endsWith("&MaxWidth=1088&MaxHeight=1450"), urlOf(2880 to 3840))
        assertTrue(urlOf(1440 to 1920).endsWith("&MaxWidth=1088&MaxHeight=1450"), urlOf(1440 to 1920))
        assertTrue(urlOf(2160 to 3840).endsWith("&MaxWidth=1088&MaxHeight=1920"))
        assertTrue(urlOf(3840 to 2160).endsWith("&MaxWidth=1920&MaxHeight=1080"))
        // A 2160 square is scaled to 1088 high, never more.
        assertTrue(urlOf(2160 to 2160).endsWith("&MaxWidth=1920&MaxHeight=1088"), urlOf(2160 to 2160))
        // An upstream link's larger values come down to the same fitted size.
        val upstream = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/m1/master.m3u8?stream_token=t&MaxWidth=1920&MaxHeight=1920"}],"PlaySessionId":"p"}""")
        assertTrue((sized(upstream, 1920 to 1088, 2880 to 3840).resolve("m1").source as PlaybackSource.Remote).url.endsWith("&MaxWidth=1088&MaxHeight=1450"))
    }

    @Test
    fun aPicturesRotationDecidesItsOrientationAndItsDisplayedSize() = runTest {
        // A phone's portrait video is stored 3840 x 2160 and rotated; the server rotates before scaling.
        assertTrue(urlOf(3840 to 2160, rotation = -90).endsWith("&MaxWidth=1088&MaxHeight=1920"), urlOf(3840 to 2160, rotation = -90))
        assertTrue(urlOf(3840 to 2160, rotation = 90).endsWith("&MaxWidth=1088&MaxHeight=1920"))
        assertTrue(urlOf(2160 to 3840, rotation = 90).endsWith("&MaxWidth=1920&MaxHeight=1080"), urlOf(2160 to 3840, rotation = 90))
        assertTrue(urlOf(3840 to 2160, rotation = 180).endsWith("&MaxWidth=1920&MaxHeight=1080"))
        // A rotated picture that fits as displayed asks for no size.
        assertTrue("MaxHeight" !in urlOf(1920 to 1080, rotation = 90, size = 1920 to 1088))
    }

    @Test
    fun aPictureTheDeviceDecodesAsItIsKeepsTheServersH264StreamCopy() = runTest {
        // rust-impl only copies H.264 when no size is asked for.
        for (picture in listOf(1920 to 1080, 1280 to 720, 1920 to 1088)) {
            val url = (sized(transcodeOnly, 1920 to 1088, picture).resolve("m1").source as PlaybackSource.Remote).url
            assertTrue("MaxHeight" !in url, "$picture $url")
        }
        // A portrait picture that fits the bound turned round fits too; one that doesn't is scaled.
        assertTrue("MaxHeight" !in (sized(transcodeOnly, 1920 to 1088, 1080 to 1920).resolve("m1").source as PlaybackSource.Remote).url)
        assertTrue("MaxHeight" in (sized(transcodeOnly, 1920 to 1088, 2160 to 3840).resolve("m1").source as PlaybackSource.Remote).url)
        // 4:3 1920 x 1440 does not fit 1920 x 1088 either way round (a square bound would let it through).
        assertTrue("MaxHeight=1088" in (sized(transcodeOnly, 1920 to 1088, 1920 to 1440).resolve("m1").source as PlaybackSource.Remote).url)
        // Too wide alone is too large; a picture of unknown size is left alone.
        assertTrue("MaxWidth" in (sized(transcodeOnly, 1920 to 1088, 2560 to 1080).resolve("m1").source as PlaybackSource.Remote).url)
        assertTrue("MaxHeight" !in (sized(transcodeOnly, 1920 to 1088, null).resolve("m1").source as PlaybackSource.Remote).url)
    }

    @Test
    fun aTranscodeLoadsOnlyTheSidecarFilesAndTheOtherTextSubtitlesWaitToBePicked() = runTest {
        val r = resolver({ transcodeOnly }).resolve("m1")
        // Each embedded subtitle taken from the server is an extraction of the whole file: only the one in use is loaded.
        assertEquals(listOf(ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/5/Stream.srt?ApiKey=tok", "ENG (srt)", "eng", index = 5)), r.subtitles)
        assertEquals(listOf(3), r.unloadedSubtitles.map { it.index }) // the picture subtitle can't be shown, so it is not offered at all
        assertEquals(listOf(0, 1, 2, 3, 5), r.streams.map { it.index })
        assertTrue(!r.streams.single { it.index == 3 }.isExternal)
    }

    @Test
    fun theSubtitleThePreferencesAskForIsLoadedAsAFile() = runTest {
        val r = resolver({ transcodeOnly }, prefs = SubtitlePrefs("eng", "Always")).resolve("m1")
        assertEquals(
            listOf(
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/3/Stream.vtt?ApiKey=tok", "English (embedded)", "eng", index = 3),
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/5/Stream.srt?ApiKey=tok", "ENG (srt)", "eng", index = 5),
            ),
            r.subtitles,
        )
        assertTrue(r.streams.single { it.index == 3 }.isExternal) // so the menu pairs the file with its stream
        assertTrue(r.unloadedSubtitles.isEmpty())
    }

    @Test
    fun aChosenSubtitleBeatsThePreferencesAndOffIsAChoice() = runTest {
        val always = SubtitlePrefs("eng", "Always")
        val picked = resolver({ transcodeOnly }).resolveWith("m1", PlaybackChoice(subtitleStreamIndex = 3, keepSubtitle = true))
        assertEquals(listOf(3, 5), picked.subtitles.map { it.index })
        val off = resolver({ transcodeOnly }, prefs = always).resolveWith("m1", PlaybackChoice(subtitleStreamIndex = null, keepSubtitle = true))
        assertEquals(listOf(5), off.subtitles.map { it.index })
        assertEquals(listOf(3), off.unloadedSubtitles.map { it.index })
    }

    @Test
    fun aDirectPlayLeavesEverySubtitleToThePlayer() = runTest {
        val r = resolver({ directPlay }, prefs = SubtitlePrefs("eng", "Always")).resolve("m1")
        assertEquals(listOf(5), r.subtitles.map { it.index })
        assertTrue(r.unloadedSubtitles.isEmpty())
    }

    @Test
    fun anAnswerThatOnlyAllowsDirectStreamPlaysItsDirectStreamUrl() = runTest {
        val streamOnly = answer(
            """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":true,
               "DirectStreamUrl":"/Videos/m1/stream.mp4?mediaSourceId=ms1"}],"PlaySessionId":"ps3"}""",
        )
        val r = resolver({ streamOnly }).resolve("m1")
        assertEquals(PlaybackSource.Remote("http://h/Videos/m1/stream.mp4?mediaSourceId=ms1&ApiKey=tok"), r.source)
        assertEquals(PlayMethod.DirectStream, r.playMethod)
    }

    @Test
    fun aTranscodeLinkWithoutATokenGetsTheApiKey() = runTest {
        val plain = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1"}],"PlaySessionId":"p"}""")
        val r = resolver({ plain }).resolve("m1")
        assertEquals(PlaybackSource.Remote("http://h/Videos/m1/master.m3u8?MediaSourceId=ms1&ApiKey=tok"), r.source)
    }

    @Test
    fun aServerUnderAPathKeepsItsPathInTheLinks() = runTest {
        val session = testSession.copy(serverUrl = "https://host/jellyfin")
        val r = resolver({ transcodeOnly }, session).resolve("m1")
        assertTrue((r.source as PlaybackSource.Remote).url.startsWith("https://host/jellyfin/Videos/m1/master.m3u8?"))
    }

    @Test
    fun aLinkThatCarriesAnApiKeyInAnyCaseGetsNoSecondOne() = runTest {
        for (key in listOf("ApiKey=abc", "apikey=abc", "api_key=abc", "API_KEY=abc")) {
            val keyed = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/m1/master.m3u8?$key"}],"PlaySessionId":"p"}""")
            assertEquals(PlaybackSource.Remote("http://h/Videos/m1/master.m3u8?$key"), resolver({ keyed }).resolve("m1").source, key)
        }
    }

    @Test
    fun aLinkToAnotherHostIsNotFollowed() = runTest {
        val elsewhere = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"http://evil.example/master.m3u8?stream_token=x"}],"PlaySessionId":"p"}""")
        val r = resolver({ elsewhere }).resolve("m1")
        assertEquals(PlaybackSource.Remote("http://h/Videos/m1/stream?static=true&mediaSourceId=ms1&ApiKey=tok"), r.source)
        assertEquals(PlayMethod.DirectPlay, r.playMethod)
    }

    @Test
    fun aServerWithoutPlaybackInfoOrThatFailsPlaysTheOriginalFile() = runTest {
        for (failure in listOf<Exception>(ApiException.NotFound(), ApiException.Network(java.io.IOException("down")), ApiException.Http(500))) {
            val r = resolver({ throw failure }).resolve("m1")
            assertEquals(PlaybackSource.Remote("http://h/Videos/m1/stream?static=true&mediaSourceId=ms1&ApiKey=tok"), r.source)
            assertEquals(PlayMethod.DirectPlay, r.playMethod)
            assertNull(r.playSessionId)
        }
    }

    @Test
    fun anAnswerThatSaysNothingAboutDirectPlayPlaysTheOriginalFile() = runTest {
        val silent = answer("""{"MediaSources":[{"Id":"ms1","TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1"}],"PlaySessionId":"p"}""")
        val r = resolver({ silent }).resolve("m1")
        assertEquals(PlayMethod.DirectPlay, r.playMethod)
        assertTrue((r.source as PlaybackSource.Remote).url.contains("static=true"))
        assertEquals("p", r.playSessionId)
    }

    @Test
    fun anEmptyAnswerPlaysTheOriginalFile() = runTest {
        val r = resolver({ PlaybackInfoResponse() }).resolve("m1")
        assertEquals(PlayMethod.DirectPlay, r.playMethod)
    }

    @Test
    fun withoutNegotiationNothingIsAsked() = runTest {
        val r = PlaybackSourceResolver(itemSource, { testSession }).resolve("m1")
        assertEquals(PlayMethod.DirectPlay, r.playMethod)
        assertNull(r.playSessionId)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aChosenAudioTrackIsAskedFor() = runTest {
        resolver({ transcodeOnly }).resolveWith("m1", PlaybackChoice(audioStreamIndex = 1))
        assertEquals(1, asked.single().audioStreamIndex)
    }

    @Test
    fun afterADecodeFailureTheServerIsAskedToTranscodeAndNothingElseIsAccepted() = runTest {
        // A server that ignores the flags still offers direct play: the transcode link is used all the same.
        val r = resolver({ directPlay }).resolveWith("m1", PlaybackChoice(afterDecodeFailure = true))
        val sent = asked.single()
        assertEquals(false, sent.enableDirectPlay)
        assertEquals(false, sent.enableDirectStream)
        assertEquals(false, sent.allowVideoStreamCopy)
        assertEquals(false, sent.allowAudioStreamCopy)
        assertEquals(PlayMethod.Transcode, r.playMethod)
        assertTrue((r.source as PlaybackSource.Remote).url.contains("master.m3u8"))
        assertEquals("ps1", r.playSessionId)
    }

    @Test
    fun afterADecodeFailureWithoutATranscodeLinkTheOriginalIsAllThereIs() = runTest {
        val noLink = answer("""{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":true}],"PlaySessionId":"p"}""")
        val r = resolver({ noLink }).resolveWith("m1", PlaybackChoice(afterDecodeFailure = true))
        assertEquals(PlayMethod.DirectPlay, r.playMethod)
    }

    @Test
    fun anItemThatFailedToDecodeIsTranscodedFromThenOn() = runTest {
        val res = resolver({ directPlay })
        res.resolveWith("m1", PlaybackChoice(afterDecodeFailure = true))
        asked.clear()
        val again = res.resolve("m1")
        assertEquals(false, asked.single().enableDirectPlay)
        assertEquals(PlayMethod.Transcode, again.playMethod)
        // Another item is not affected.
        asked.clear()
        assertFalse(resolver({ directPlay }).resolve("m1").playMethod == PlayMethod.Transcode)
    }

    @Test
    fun aDownloadIsNeverNegotiated() = runTest {
        val downloaded = dev.jellyfinrust.client.download.LocalMedia("/data/m1.mkv", item, emptyList())
        val res = PlaybackSourceResolver(
            ItemSource { throw ApiException.Network(java.io.IOException("offline")) }, { testSession }, local = { downloaded },
            negotiation = PlaybackNegotiation({ _, _ -> error("not asked") }, { error("not measured") }, { error("no profile") }),
        )
        val r = res.resolve("m1")
        assertEquals(PlaybackSource.Local("/data/m1.mkv"), r.source)
        assertEquals(PlayMethod.DirectPlay, r.playMethod)
    }

    @Test
    fun aSubtitleDeliveryUrlOfTheAnswerIsUsed() = runTest {
        val delivered = answer(
            """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,
               "TranscodingUrl":"/Videos/m1/master.m3u8?stream_token=t",
               "MediaStreams":[{"Index":3,"Type":"Subtitle","Codec":"subrip","DeliveryMethod":"External","DeliveryUrl":"/Videos/m1/ms1/Subtitles/3/0/Stream.vtt"}]}],"PlaySessionId":"p"}""",
        )
        val r = resolver({ delivered }).resolveWith("m1", PlaybackChoice(subtitleStreamIndex = 3, keepSubtitle = true))
        assertEquals("http://h/Videos/m1/ms1/Subtitles/3/0/Stream.vtt?ApiKey=tok", r.subtitles.first { it.index == 3 }.uri)
    }

    private val resumed = ItemSource { item.copy(userData = dev.jellyfinrust.client.api.UserItemDataDto(playbackPositionTicks = 7_510_000_000)) }

    private fun resumedResolver(reply: PlaybackInfoResponse) = PlaybackSourceResolver(
        resumed, { testSession },
        negotiation = PlaybackNegotiation({ _, _ -> reply }, { 20_000_000 }, { DeviceProfile("Test", it) }),
    )

    @Test
    fun aTranscodeStartsAtTheResumePointOfTheItemSoItsTimelineHasAnOffset() = runTest {
        val r = resumedResolver(transcodeOnly).resolve("m1")
        assertTrue((r.source as PlaybackSource.Remote).url.endsWith("&StartTimeTicks=7510000000"))
        assertEquals(751_000L, r.streamOffsetMs)
        assertEquals(751_000L, r.startPositionMs)
        // The server shifts the subtitle file to the transcode's timeline.
        assertTrue(r.subtitles.all { it.uri.contains("StartTimeTicks=7510000000") })
    }

    @Test
    fun aDirectPlayResumesInThePlayerWithNoOffset() = runTest {
        val r = resumedResolver(directPlay).resolve("m1")
        assertEquals(0L, r.streamOffsetMs)
        assertEquals(751_000L, r.startPositionMs)
        assertTrue(!(r.source as PlaybackSource.Remote).url.contains("StartTimeTicks"))
    }

    @Test
    fun aChosenStartPositionWinsOverTheResumePoint() = runTest {
        val r = resumedResolver(transcodeOnly).resolveWith("m1", PlaybackChoice(startPositionMs = 90_000))
        assertTrue((r.source as PlaybackSource.Remote).url.endsWith("&StartTimeTicks=900000000"))
        assertEquals(90_000L, r.streamOffsetMs)
        assertEquals(751_000L, r.startPositionMs) // the item's resume point stays what the start report carries
        val fromStart = resumedResolver(transcodeOnly).resolveWith("m1", PlaybackChoice(startPositionMs = 0))
        assertEquals(0L, fromStart.streamOffsetMs)
        assertEquals(751_000L, fromStart.startPositionMs) // a restart keeps the resume point until it plays
        assertTrue(!(fromStart.source as PlaybackSource.Remote).url.contains("StartTimeTicks"))
    }

    @Test
    fun theProfileAndTheSizeAreWorkedOutOffTheCallersThread() = runTest {
        // The device lists its codecs to build them: never on the UI thread the resolver is called from.
        val threads = java.util.concurrent.CopyOnWriteArrayList<String>()
        val res = PlaybackSourceResolver(
            itemSource, { testSession },
            negotiation = PlaybackNegotiation(
                { _, _ -> transcodeOnly }, { 20_000_000 },
                { threads += Thread.currentThread().name; DeviceProfile("Test", it) },
                maxVideoSize = { threads += Thread.currentThread().name; 1920 to 1088 },
            ),
        )
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "pretend-ui-thread") }
        try {
            kotlinx.coroutines.withContext(caller.asCoroutineDispatcher()) { res.resolve("m1") }
        } finally {
            caller.shutdown()
        }
        assertEquals(2, threads.size)
        assertTrue(threads.none { it == "pretend-ui-thread" }, threads.toString())
    }

    @Test
    fun aPictureSubtitleThatComesFirstDoesNotHideTheTextOneThePreferencesWant() = runTest {
        // English PGS first and English SRT later: the PGS can't be shown on a transcode, so the SRT is the English one.
        val mixed = listOf(
            MediaStream(0, "Video", "hevc"),
            MediaStream(1, "Audio", "aac", "eng", isDefault = true),
            MediaStream(2, "Subtitle", "hdmv_pgs_subtitle", "eng", "PGS"),
            MediaStream(3, "Subtitle", "subrip", "eng", "English SRT"),
        )
        val res = PlaybackSourceResolver(
            ItemSource { item.copy(mediaSources = listOf(MediaSourceInfo("ms1", "matroska", mediaStreams = mixed))) }, { testSession },
            subtitlePrefs = { SubtitlePrefs("eng", "Always") },
            negotiation = PlaybackNegotiation({ _, _ -> transcodeOnly }, { 20_000_000 }, { DeviceProfile("Test", it) }),
        )
        val r = res.resolve("m1")
        assertEquals(listOf(3), r.subtitles.map { it.index })
        assertEquals(3, defaultSubtitleIndex(r.streams, r.subtitlePrefs)) // what the model starts on is what was loaded
    }
}

package dev.jellyfinrust.client.api

import dev.jellyfinrust.client.data.credentials
import dev.jellyfinrust.client.playback.DeviceProfile
import dev.jellyfinrust.client.playback.DirectPlayProfile
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.testSession
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import io.ktor.utils.io.writeFully
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackInfoApiTest {
    private val server = MockServer()
    private val api = JellyfinApi(createHttpClient(server.engine), ClientInfo("Tablet", "d1")) { testSession.credentials() }

    /** What a server that honours the profile answers when the file direct plays. */
    private val directPlayAnswer = """
        {"MediaSources":[{"Protocol":"File","Id":"ms1","Container":"matroska","Size":19675354,"RunTimeTicks":600210000,
          "SupportsTranscoding":true,"SupportsDirectStream":true,"SupportsDirectPlay":true,
          "DirectStreamUrl":"/Videos/m1/stream?static=true",
          "TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps1&stream_token=st1.abc",
          "TranscodingSubProtocol":"hls","TranscodingContainer":"ts",
          "MediaStreams":[{"Codec":"h264","Type":"Video","Index":0,"IsDefault":true},{"Codec":"aac","Type":"Audio","Index":1,"IsDefault":true,"Channels":2}]}],
         "PlaySessionId":"ps1"}
    """.trimIndent()

    @Test
    fun postsTheProfileAndTheChoicesAndReadsADirectPlayAnswer() = runTest {
        server.json("/Items/m1/PlaybackInfo", directPlayAnswer)
        val request = PlaybackInfoRequest(
            deviceProfile = DeviceProfile("Tablet", 20_000_000, listOf(DirectPlayProfile("Video", "mkv", "h264", "aac"))),
            maxStreamingBitrate = 20_000_000,
            audioStreamIndex = 1,
            startTimeTicks = 1_500_000_000,
            mediaSourceId = "ms1",
        )
        val info = api.playbackInfo("m1", request)

        val sent = server.requests.single()
        assertEquals(HttpMethod.Post, sent.method)
        assertEquals("u1", sent.url.parameters["UserId"])
        assertTrue("Token=\"tok\"" in sent.headers["Authorization"]!!)
        val body = ApiJson.parseToJsonElement((sent.body as TextContent).text).jsonObject
        assertEquals("Tablet", body["DeviceProfile"]!!.jsonObject["Name"]!!.jsonPrimitive.content)
        assertEquals(20_000_000, body["MaxStreamingBitrate"]!!.jsonPrimitive.content.toLong())
        assertEquals(1, body["AudioStreamIndex"]!!.jsonPrimitive.int)
        assertEquals("ms1", body["MediaSourceId"]!!.jsonPrimitive.content)
        assertTrue(body["IsPlayback"]!!.jsonPrimitive.boolean)
        // What isn't asked is not sent: the server then takes its defaults.
        assertTrue("EnableDirectPlay" !in body && "AllowVideoStreamCopy" !in body)

        assertEquals("ps1", info.playSessionId)
        val source = info.mediaSources.single()
        assertEquals(true, source.supportsDirectPlay)
        assertEquals(true, source.supportsDirectStream)
        assertEquals("/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps1&stream_token=st1.abc", source.transcodingUrl)
        assertEquals("hls", source.transcodingSubProtocol)
        assertEquals(listOf("Video", "Audio"), source.mediaStreams.map { it.type })
    }

    @Test
    fun theRetryFlagsAreSentAsGiven() = runTest {
        server.json("/Items/m1/PlaybackInfo", directPlayAnswer)
        api.playbackInfo(
            "m1",
            PlaybackInfoRequest(
                enableDirectPlay = false, enableDirectStream = false, allowVideoStreamCopy = false, allowAudioStreamCopy = false,
            ),
        )
        val body = ApiJson.parseToJsonElement((server.requests.single().body as TextContent).text).jsonObject
        for (flag in listOf("EnableDirectPlay", "EnableDirectStream", "AllowVideoStreamCopy", "AllowAudioStreamCopy")) {
            assertFalse(body[flag]!!.jsonPrimitive.boolean, flag)
        }
        assertFalse("DeviceProfile" in body)
    }

    @Test
    fun aTranscodeOnlyAnswerIsRead() = runTest {
        server.json(
            "/Items/m1/PlaybackInfo",
            """{"MediaSources":[{"Id":"ms1","SupportsDirectPlay":false,"SupportsDirectStream":false,"SupportsTranscoding":true,
              "TranscodingUrl":"/Videos/m1/master.m3u8?MediaSourceId=ms1&PlaySessionId=ps2&stream_token=t&VideoBitrate=6000000",
              "TranscodingSubProtocol":"hls","MediaStreams":[]}],"PlaySessionId":"ps2"}""",
        )
        val source = api.playbackInfo("m1", PlaybackInfoRequest()).mediaSources.single()
        assertEquals(false, source.supportsDirectPlay)
        assertEquals(false, source.supportsDirectStream)
        assertNull(source.directStreamUrl)
        assertTrue(source.transcodingUrl!!.endsWith("VideoBitrate=6000000"))
    }

    @Test
    fun anOlderServerWithoutTheFlagsLeavesThemUnknown() = runTest {
        server.json("/Items/m1/PlaybackInfo", """{"MediaSources":[{"Id":"ms1","MediaStreams":[]}],"PlaySessionId":"p"}""")
        val source = api.playbackInfo("m1", PlaybackInfoRequest()).mediaSources.single()
        assertNull(source.supportsDirectPlay)
        assertNull(source.transcodingUrl)
    }

    @Test
    fun aMissingEndpointIsNotFoundAndANetworkFailureIsNetwork() = runTest {
        assertFailsWith<ApiException.NotFound> { api.playbackInfo("m1", PlaybackInfoRequest()) }
        server.on("/Items/m1/PlaybackInfo") { throw kotlinx.io.IOException("down") }
        assertFailsWith<ApiException.Network> { api.playbackInfo("m1", PlaybackInfoRequest()) }
    }

    @Test
    // Real time: in runTest the read's time budget is virtual and can run out before the bytes arrive.
    fun theBitrateTestCountsTheBytesWithoutKeepingThem() = runBlocking {
        server.on("/Playback/BitrateTest") { respond(ByteArray(300_000), HttpStatusCode.OK) }
        assertEquals(300_000L, api.bitrateTestDownload(300_000))
        assertEquals("300000", server.requests.single().url.parameters["Size"])
    }

    @Test
    fun aBitrateTestThatRunsOutOfTimeReturnsWhatArrivedInsteadOfFailing() = runBlocking {
        server.on("/Playback/BitrateTest") {
            val channel = io.ktor.utils.io.ByteChannel(autoFlush = true)
            kotlinx.coroutines.GlobalScope.launch {
                channel.writeFully(ByteArray(100_000))
                kotlinx.coroutines.awaitCancellation()
            }
            respond(channel, HttpStatusCode.OK)
        }
        val started = System.nanoTime()
        assertEquals(100_000L, api.bitrateTestDownload(4_000_000, timeoutMs = 300))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
    }

    @Test
    fun theBitrateTestOfAnOlderServerFails() = runTest {
        assertFailsWith<ApiException.NotFound> { api.bitrateTestDownload(1_000_000) }
    }
}

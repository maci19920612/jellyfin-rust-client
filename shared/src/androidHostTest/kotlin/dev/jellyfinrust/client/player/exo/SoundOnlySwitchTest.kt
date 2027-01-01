package dev.jellyfinrust.client.player.exo

import android.app.Activity
import android.app.Application
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.sun.net.httpserver.HttpServer
import dev.jellyfinrust.client.platform.AppVisibility
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Switches sound only on and off in the whole Android player while it plays a stream, and looks at what it asks the server for.
 * The streams are a minute of test picture with a key frame every 10 s, as films often have. Made with
 * `ffmpeg -f lavfi -i testsrc=s=64x36:r=12 -f lavfi -i "sine=f=330:r=8000" -t 60 -c:v libx264 -preset veryslow -bf 0 -g 120 -keyint_min 120
 * -sc_threshold 0 -pix_fmt yuv420p`, then `-c:a pcm_u8 -ac 1 sound-only.mkv` and, as the server's transcodes are,
 * `-c:a aac -b:a 16k -f hls -hls_time 10 -hls_list_size 0 -hls_playlist_type vod sound-only.m3u8`.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SoundOnlySwitchTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val requests = CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { exchange ->
            val name = exchange.requestURI.path
            val range = exchange.requestHeaders.getFirst("Range")
            requests += name + (range?.let { " $it" } ?: "")
            val all = SoundOnlySwitchTest::class.java.getResourceAsStream(name)!!.readBytes()
            val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            if (range != null) exchange.responseHeaders.add("Content-Range", "bytes $from-${all.size - 1}/${all.size}")
            exchange.sendResponseHeaders(if (range != null) 206 else 200, (all.size - from).toLong())
            exchange.responseBody.use { it.write(all, from, all.size - from) }
        }
        start()
    }
    private lateinit var player: ExoVideoPlayer

    @Before
    fun decoders() {
        decoder("test.avc", MediaFormat.createVideoFormat("video/avc", 1920, 1080), MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel51)
        decoder("test.aac", MediaFormat.createAudioFormat("audio/mp4a-latm", 48_000, 2), MediaCodecInfo.CodecProfileLevel.AACObjectLC, 0)
        val visibility = AppVisibility(app)
        Robolectric.buildActivity(Activity::class.java).setup() // the app is on screen
        // Silence: 1024 samples of 16 bits for each packet, as AAC has.
        ShadowMediaCodec.addDecoder("test.aac", ShadowMediaCodec.CodecConfig(8_192, 2_048) { packet, sound ->
            packet.position(packet.limit())
            sound.put(ByteArray(2_048))
        })
        ShadowMediaCodec.addDecoder("test.avc", ShadowMediaCodec.CodecConfig(100_000, 100_000) { packet, picture ->
            packet.position(packet.limit())
            picture.put(0)
        })
        player = ExoVideoPlayer(app, visibility)
        idle()
    }

    private fun decoder(name: String, format: MediaFormat, profile: Int, level: Int) {
        val capabilities = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(format)
            .setProfileLevels(arrayOf(MediaCodecInfo.CodecProfileLevel().apply { this.profile = profile; this.level = level }))
        if (format.getString(MediaFormat.KEY_MIME)!!.startsWith("video/")) capabilities.setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible))
        ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName(name).setCapabilities(capabilities.build()).build())
    }

    @After
    fun release() {
        player.release()
        idle()
        server.stop(0)
        ShadowMediaCodecList.reset()
        ShadowMediaCodec.clearCodecs()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        repeat(2000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            if (condition()) return
            Thread.sleep(2)
        }
        throw AssertionError("$what: never; at ${player.exo?.currentPosition} ms, ${player.state.value}, asked for $requests")
    }

    private fun videoOn() = player.exo!!.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)

    private fun switchesWithoutInterruption(file: String) {
        player.open(PlaybackSource.Remote("http://127.0.0.1:${server.address.port}/$file"), emptyList(), 0)
        waitUntil("it plays") { player.state.value.status == PlayerStatus.Playing && videoOn() }
        waitUntil("it is past a key frame") { player.exo!!.currentPosition > 12_000 }
        player.setSoundOnly(true)
        waitUntil("the picture is off") { !videoOn() }
        val off = player.exo!!.currentPosition
        waitUntil("the sound plays on") { player.exo!!.currentPosition > off + 4_000 }

        val asked = requests.size
        val at = player.exo!!.currentPosition
        var interrupted = false
        player.exo!!.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) interrupted = true
            }
        })
        player.setSoundOnly(false)
        waitUntil("the picture is on") { videoOn() }
        waitUntil("it plays on") { player.exo!!.currentPosition > at + 2_000 }
        val before = requests.take(asked).map { it.substringBefore(' ') }
        assertEquals("loaded again", emptyList<String>(), requests.drop(asked).filter { it.substringBefore(' ') in before })
        assertTrue("the sound stopped", !interrupted)
    }

    @Test
    fun aStreamPlaysOnWhenThePictureComesBack() = switchesWithoutInterruption("sound-only.mkv")

    @Test
    fun aTranscodePlaysOnWhenThePictureComesBack() = switchesWithoutInterruption("sound-only.m3u8")
}

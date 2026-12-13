package dev.jellyfinrust.client.player.mpv

import com.sun.net.httpserver.HttpServer
import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Plays the 2 s test clip through the staged libmpv, without sound. Skipped when libmpv isn't staged. */
class MpvPlayerTest {
    private var player: MpvPlayer? = null

    private fun newPlayer(): MpvPlayer {
        val api = MpvLibraryLoader.load(listOf(MpvTestSupport.libraryDirOrSkip()))
        return MpvPlayer(api, mpvOptions() + ("ao" to "null")).also { player = it }
    }

    @AfterTest
    fun release() {
        player?.release()
    }

    private suspend fun MpvPlayer.awaitState(timeoutMs: Long = 6_000, predicate: (PlayerState) -> Boolean): PlayerState =
        withTimeout(timeoutMs) { state.first(predicate) }

    @Test
    fun playsToTheEnd() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing }
        val ended = p.awaitState { it.status == PlayerStatus.Ended }
        assertEquals(2_000.0, ended.durationMs.toDouble(), 100.0)
        assertEquals(64 to 36, ended.videoWidth to ended.videoHeight)
        assertEquals(1, ended.audioTracks.size)
    }

    @Test
    fun startsAtTheGivenPositionAndPauses() = runBlocking<Unit> {
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), emptyList(), 1_000)
        val paused = p.awaitState { it.status == PlayerStatus.Paused && it.positionMs >= 900 }
        assertTrue(paused.positionMs in 900..1_100, "position ${paused.positionMs}")
        p.seekTo(250)
        p.awaitState { it.positionMs in 200..300 }
        p.setVolume(150)
        assertEquals(100, p.awaitState { it.volume == 100 }.volume)
        p.setVolume(40)
        p.awaitState { it.volume == 40 }
        p.setMuted(true)
        p.awaitState { it.muted }
    }

    @Test
    fun addsExternalSubtitlesAndSelectsThem() = runBlocking<Unit> {
        val srt = File.createTempFile("jfr-sub", ".srt").apply {
            writeText("1\n00:00:00,000 --> 00:00:02,000\nHello\n")
            deleteOnExit()
        }
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), listOf(ExternalSubtitle(srt.absolutePath, "English (srt)", "eng")), 0)
        val withSub = p.awaitState { it.subtitleTracks.isNotEmpty() }
        val track = withSub.subtitleTracks.single()
        assertEquals("English (srt)", track.title)
        assertEquals("eng", track.language)
        assertTrue(track.external)
        p.selectSubtitle(track.id)
        p.awaitState { s -> s.subtitleTracks.any { it.selected } }
        p.selectSubtitle(null)
        p.awaitState { s -> s.subtitleTracks.none { it.selected } }
    }

    @Test
    fun sendsTheHeaderForRemoteSources() = runBlocking<Unit> {
        val clip = Files.readAllBytes(File(MpvTestSupport.clipPath).toPath())
        val auth = """MediaBrowser Client="Jellyfin Rust", Device="Mac", Token="secret""""
        val seen = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/Videos/1/stream") { exchange ->
                val header = exchange.requestHeaders.getFirst("Authorization")
                synchronized(seen) { seen += header }
                if (header != auth) {
                    exchange.sendResponseHeaders(401, -1)
                } else {
                    exchange.responseHeaders.add("Content-Type", "video/mp4")
                    exchange.sendResponseHeaders(200, clip.size.toLong())
                    exchange.responseBody.use { it.write(clip) }
                }
                exchange.close()
            }
            start()
        }
        try {
            val p = newPlayer()
            val url = "http://127.0.0.1:${server.address.port}/Videos/1/stream?static=true"
            p.open(PlaybackSource.Remote(url, mapOf("Authorization" to auth)), emptyList(), 0)
            val loaded = p.awaitState { it.durationMs > 0 || it.status == PlayerStatus.Error }
            assertEquals(null, loaded.error, "requests sent: $seen")
            assertTrue(synchronized(seen) { seen.isNotEmpty() && seen.all { it == auth } }, "headers: $seen")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun missingFileIsAnError() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local("/does/not/exist.mkv"), emptyList(), 0)
        val failed = p.awaitState { it.status == PlayerStatus.Error }
        assertEquals("Couldn't play this file.", failed.error)
    }

    @Test
    fun releaseIsIdempotent() {
        val p = newPlayer()
        p.release()
        p.release()
        p.setPaused(true) // ignored after release
        player = null
    }
}

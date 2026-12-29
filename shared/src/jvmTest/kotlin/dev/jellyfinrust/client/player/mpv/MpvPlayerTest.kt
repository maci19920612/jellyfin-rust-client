package dev.jellyfinrust.client.player.mpv

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.net.httpserver.HttpServer
import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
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

    /** A skip into the end or past it, where a relative seek ends differently from version to version. */
    private fun aSkipEnds(deltaMs: Long, paused: Boolean, startMs: Long = 0) = runBlocking<Unit> {
        val p = newPlayer()
        p.setPaused(paused)
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), emptyList(), startMs)
        p.awaitState { it.status == (if (paused) PlayerStatus.Paused else PlayerStatus.Playing) && it.durationMs > 0 }
        p.seekBy(deltaMs)
        // Long before the clip (2 s) would have played to its end.
        val ended = p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Ended }
        assertTrue(ended.positionMs > 1_800, "position ${ended.positionMs}")
        // And it is no end any more once it plays again.
        p.seekTo(0)
        p.setPaused(false)
        p.awaitState { it.status == PlayerStatus.Playing && it.positionMs < 1_000 }
        p.awaitState { it.status == PlayerStatus.Ended }
    }

    @Test
    fun aSkipPastTheEndEnds() = aSkipEnds(30_000, paused = false)

    @Test
    fun aSkipBehindTheLastKeyframeEnds() = aSkipEnds(1_200, paused = false, startMs = 700)

    @Test
    fun aSkipPastTheEndWhilePausedEnds() = aSkipEnds(30_000, paused = true)

    @Test
    fun aSkipIntoTheMiddleOfAShortFileStaysThere() = runBlocking<Unit> {
        // The clip has no keyframe after its first: a relative seek would run into the end.
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Paused && it.durationMs > 0 }
        p.seekBy(1_000)
        p.awaitState { it.positionMs in 900..1_100 }
        delay(500)
        assertEquals(PlayerStatus.Paused, p.state.value.status)
        assertTrue(p.state.value.positionMs in 900..1_100, "position ${p.state.value.positionMs}")
    }

    @Test
    fun aSeekToTheEndEndsThere() = aSeekEnds(paused = false)

    @Test
    fun aSeekToTheEndWhilePausedEndsThere() = aSeekEnds(paused = true)

    private fun aSeekEnds(paused: Boolean) = runBlocking<Unit> {
        val p = newPlayer()
        p.setPaused(paused)
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), emptyList(), 0)
        val length = p.awaitState { it.status == (if (paused) PlayerStatus.Paused else PlayerStatus.Playing) && it.durationMs > 0 }.durationMs
        p.seekTo(length)
        val ended = p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Ended }
        assertTrue(ended.positionMs > 1_800, "position ${ended.positionMs}")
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
        // Named like a download's file, so the player's track can say which stream it is.
        val srt = File(Files.createTempDirectory("jfr-sub").toFile().apply { deleteOnExit() }, "7.srt").apply {
            writeText("1\n00:00:00,000 --> 00:00:02,000\nHello\n")
            deleteOnExit()
        }
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), listOf(ExternalSubtitle(srt.absolutePath, "English (srt)", "eng", index = 7)), 0)
        val withSub = p.awaitState { it.subtitleTracks.isNotEmpty() }
        val track = withSub.subtitleTracks.single()
        assertEquals("English (srt)", track.title)
        assertEquals("eng", track.language)
        assertTrue(track.external)
        assertEquals(7, track.streamIndex)
        assertTrue(!track.selected, "subtitles start off")
        p.selectSubtitle(track.id)
        p.awaitState { s -> s.subtitleTracks.any { it.selected } }
        p.selectSubtitle(null)
        p.awaitState { s -> s.subtitleTracks.none { it.selected } }
    }

    @Test
    fun theTokenStaysOnTheServerWhenMpvFollowsARedirect() = runBlocking<Unit> {
        val clip = Files.readAllBytes(File(MpvTestSupport.clipPath).toPath())
        val requests = mutableListOf<String>() // "server|cdn <uri> <headers>"
        var cdnPort = 0
        fun HttpServer.record(name: String) = createContext("/") { exchange ->
            synchronized(requests) { requests += "$name ${exchange.requestURI} ${exchange.requestHeaders.entries}" }
            val authed = exchange.requestURI.rawQuery.orEmpty().split('&').contains("ApiKey=secret")
            val path = exchange.requestURI.path
            when {
                name == "cdn" && path == "/cdn/1.mp4" -> {
                    exchange.responseHeaders.add("Content-Type", "video/mp4")
                    exchange.sendResponseHeaders(200, clip.size.toLong())
                    exchange.responseBody.use { it.write(clip) }
                }
                name == "server" && !authed -> exchange.sendResponseHeaders(401, -1)
                name == "server" && path == "/Videos/1/stream" -> {
                    exchange.responseHeaders.add("Location", "http://127.0.0.1:${cdnPort}/cdn/1.mp4")
                    exchange.sendResponseHeaders(302, -1)
                }
                name == "server" && path == "/Videos/1/1/Subtitles/3/Stream.srt" -> {
                    val srt = "1\n00:00:00,000 --> 00:00:02,000\nHello\n".toByteArray()
                    exchange.sendResponseHeaders(200, srt.size.toLong())
                    exchange.responseBody.use { it.write(srt) }
                }
                else -> exchange.sendResponseHeaders(404, -1)
            }
            exchange.close()
        }
        val cdn = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { record("cdn"); start() }
        cdnPort = cdn.address.port
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { record("server"); start() }
        try {
            val p = newPlayer()
            p.setPaused(true)
            val base = "http://127.0.0.1:${server.address.port}"
            p.open(
                PlaybackSource.Remote("$base/Videos/1/stream?static=true&ApiKey=secret"),
                listOf(ExternalSubtitle("$base/Videos/1/1/Subtitles/3/Stream.srt?ApiKey=secret", "English", "eng")),
                0,
            )
            val loaded = p.awaitState { (it.durationMs > 0 && it.subtitleTracks.isNotEmpty()) || it.status == PlayerStatus.Error }
            val seen = synchronized(requests) { requests.toList() }
            assertEquals(null, loaded.error, "requests: $seen")
            assertTrue(seen.any { it.startsWith("cdn /cdn/1.mp4") }, "requests: $seen")
            assertTrue(seen.none { it.contains("Authorization", ignoreCase = true) }, "requests: $seen")
            assertTrue(seen.filter { it.startsWith("cdn ") }.none { "secret" in it }, "requests: $seen")
        } finally {
            server.stop(0)
            cdn.stop(0)
        }
    }

    @Test
    fun aSlowSubtitleDoesntHoldUpOtherCommands() = runBlocking<Unit> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/sub.srt") { exchange ->
                Thread.sleep(4_000) // a stalled server
                val body = "1\n00:00:00,000 --> 00:00:02,000\nHello\n".encodeToByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
                exchange.close()
            }
            start()
        }
        try {
            val p = newPlayer()
            val subtitle = ExternalSubtitle("http://127.0.0.1:${server.address.port}/sub.srt", "Slow", "eng")
            p.open(PlaybackSource.Local(MpvTestSupport.clipPath), listOf(subtitle), 0)
            p.awaitState { it.status == PlayerStatus.Playing }
            p.setPaused(true)
            p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Paused }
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
    fun startsAgainAfterSomethingChangedTheNumberLocale() {
        val api = MpvLibraryLoader.load(listOf(MpvTestSupport.libraryDirOrSkip()))
        MpvPlayer(api, mpvOptions() + ("ao" to "null")).release()
        val category = MpvLibraryLoader.lcNumeric(System.getProperty("os.name"))
        assumeTrue("no numeric locale check on this OS", category != null)
        val libc = Native.load("c", TestLibC::class.java)
        // GTK or an input method can switch the process to the user's locale after the first player.
        assumeTrue("de_DE.UTF-8 isn't installed", libc.setlocale(category!!, "de_DE.UTF-8") != null)
        try {
            newPlayer() // must not throw
        } finally {
            libc.setlocale(category, "C")
        }
    }

    private interface TestLibC : Library {
        fun setlocale(category: Int, locale: String?): Pointer?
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

package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.Credentials
import dev.jellyfinrust.client.api.Fields
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.playback.PlaybackSourceResolver
import dev.jellyfinrust.client.playback.SameOriginRedirects
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Streams Test Movie from a real server through libmpv, with the token in a header and the external
 * subtitle added from the server. Only with -Pjfr.liveServer=<url> (admin/admin) and libmpv staged.
 */
class LivePlayerTest {
    private val base: String? = System.getProperty("jfr.liveServer")

    @Test
    fun streamsTestMovieWithItsSubtitles() = runBlocking<Unit> {
        assumeTrue("set -Pjfr.liveServer to run", base != null)
        val mpv = MpvLibraryLoader.load(listOf(MpvTestSupport.libraryDirOrSkip()))
        var creds: Credentials? = null
        val clientInfo = ClientInfo("live-player-test", "live-player-test")
        val api = JellyfinApi(createHttpClient(platformEngine), clientInfo) { creds }
        val auth = api.authenticate(base!!, "admin", "admin").result
        creds = Credentials(base, auth.user.id, auth.accessToken)
        val session = Session(base, auth.serverId, auth.user.id, auth.user.name, auth.accessToken)
        val player = MpvPlayer(mpv, mpvOptions() + ("ao" to "null"))
        try {
            val movies = api.userViews().first { it.collectionType == "movies" }
            val testMovieId = api.items(movies.id, listOf("Movie"), 0, 50, Fields.GRID).items.first { it.name == "Test Movie" }.id
            val resolved = PlaybackSourceResolver(ItemSource { api.item(it) }, { session }, clientInfo, SameOriginRedirects(platformEngine.create()))
                .resolve(testMovieId)
            assertEquals(1, resolved.subtitles.size, "the external .srt")

            player.setPaused(true)
            player.open(resolved.source, resolved.subtitles, 10_000)
            val loaded = withTimeout(15_000) {
                player.state.first { (it.durationMs > 0 && it.subtitleTracks.size >= 2) || it.error != null }
            }
            assertEquals(null, loaded.error)
            assertEquals(60_000.0, loaded.durationMs.toDouble(), 1_000.0)
            assertTrue(loaded.subtitleTracks.any { it.external } && loaded.subtitleTracks.any { !it.external }, "${loaded.subtitleTracks}")
            val positioned = withTimeout(10_000) { player.state.first { it.positionMs >= 9_000 } }
            assertTrue(positioned.positionMs in 9_000..11_000, "started near 0:10, at ${positioned.positionMs}")
            println("LIVE player: ${loaded.subtitleTracks.map { "${it.id}:${it.label()}:ext=${it.external}" }} audio=${loaded.audioTracks.map { it.label() }}")
        } finally {
            player.release()
            api.logout()
        }
    }
}

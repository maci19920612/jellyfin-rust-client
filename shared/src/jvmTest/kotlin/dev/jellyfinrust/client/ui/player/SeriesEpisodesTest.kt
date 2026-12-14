package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.testing.episode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SeriesEpisodesTest {
    private val all = listOf(episode("e1", number = 1), episode("e2", number = 2), episode("e3", number = 3))
    private val downloaded = listOf(all[0], all[2])
    private val asked = mutableListOf<String>()

    private fun source(offline: Boolean, serverDown: Boolean = false) = SeriesEpisodes(
        offline = { offline },
        fromServer = { id -> asked += "server $id"; if (serverDown) throw ApiException.Network(RuntimeException("down")) else all },
        downloaded = { id -> asked += "device $id"; downloaded },
    )

    @Test
    fun onlineTheServersListIsUsed() = runTest {
        assertEquals(all, source(offline = false)(all[0]))
        assertEquals(listOf("server s1"), asked)
    }

    @Test
    fun offlineOnlyWhatIsDownloadedIsOfferedWithoutAskingTheServer() = runTest {
        assertEquals(downloaded, source(offline = true)(all[0]))
        assertEquals(listOf("device s1"), asked)
        // so next from e1 skips e2, which can't be played
        assertEquals("e3", episodeNeighbours(source(offline = true)(all[0]), all[0]).next?.id)
    }

    @Test
    fun aServerThatFailsFallsBackToTheDownloads() = runTest {
        assertEquals(downloaded, source(offline = false, serverDown = true)(all[0]))
        assertEquals(listOf("server s1", "device s1"), asked)
    }

    @Test
    fun aMovieHasNoSeries() = runTest {
        assertEquals(emptyList(), source(offline = false)(dev.jellyfinrust.client.testing.movie("m", "M")))
    }
}

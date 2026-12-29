package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.testing.episode
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import dev.jellyfinrust.client.data.ConnectionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SeriesEpisodesTest {
    private val all = listOf(episode("e1", number = 1), episode("e2", number = 2), episode("e3", number = 3))
    private val downloaded = listOf(all[0], all[2])
    private val asked = mutableListOf<String>()

    private fun source(serverDown: Boolean = false) = SeriesEpisodes(
        fromServer = { id -> asked += "server $id"; if (serverDown) throw ApiException.Network(RuntimeException("down")) else all },
        downloaded = { id -> asked += "device $id"; downloaded },
    )

    @Test
    fun onlineTheServersListIsUsed() = runTest {
        assertEquals(all, source()(all[0], false))
        assertEquals(listOf("server s1"), asked)
    }

    @Test
    fun offlineOnlyWhatIsDownloadedIsOfferedWithoutAskingTheServer() = runTest {
        assertEquals(downloaded, source()(all[0], true))
        assertEquals(listOf("device s1"), asked)
        // so next from e1 skips e2, which can't be played
        assertEquals("e3", episodeNeighbours(source()(all[0], true), all[0]).next?.id)
    }

    @Test
    fun aServerThatFailsFallsBackToTheDownloads() = runTest {
        assertEquals(downloaded, source(serverDown = true)(all[0], false))
        assertEquals(listOf("server s1", "device s1"), asked)
    }

    @Test
    fun aServerThatFailsForAnEpisodeThatIsNotDownloadedFailsTheLookup() = runTest {
        // The downloads would say that nothing follows it, and the player would close at its end.
        assertFailsWith<SeriesListFailed> { source(serverDown = true)(all[1], false) }
    }

    @Test
    fun aServerThatFailsForTheLastDownloadedEpisodeFailsTheLookup() = runTest {
        // Others may follow on the server: the lookup is made again at the end, and the player doesn't close for one failure.
        assertEquals(downloaded, assertFailsWith<SeriesListFailed> { source(serverDown = true)(all[2], false) }.downloaded)
    }

    @Test
    fun aStreamedEpisodeIsAskedOfTheServerAlsoWhileItSeemsAway() = runTest {
        assertEquals(all, source()(all[1], true))
        assertFailsWith<SeriesListFailed> { source(serverDown = true)(all[1], true) }
    }

    @Test
    fun aMovieHasNoSeries() = runTest {
        assertEquals(emptyList(), source()(dev.jellyfinrust.client.testing.movie("m", "M"), false))
    }

    @Test
    fun theOfflineFlagFollowsTheConnectionAndFiresOnlyOnChanges() = runTest {
        val state = MutableStateFlow(ConnectionState.Unknown)
        val seen = mutableListOf<Boolean>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { offlineFlag(state).collect { seen += it } }
        assertEquals(listOf(false), seen)
        state.value = ConnectionState.Online // Unknown to Online: nothing changes for the player
        assertEquals(listOf(false), seen)
        state.value = ConnectionState.Offline
        assertEquals(listOf(false, true), seen)
        state.value = ConnectionState.Online
        assertEquals(listOf(false, true, false), seen)
        job.cancel()
    }
}

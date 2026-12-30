package dev.jellyfinrust.client.ui.player

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PlayerSleepScreenUiTest {
    private val quiet = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) = Unit
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) = Unit
    }

    @Test
    fun whenTheAppCantExitTheSleepTimerLeavesThePlayer() = runComposeUiTest {
        val resolved = ResolvedPlayback(movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/v"), emptyList(), 0, "ms1")
        val model = PlayerModel(
            "m1", PlaybackResolver { resolved }, { FakeVideoPlayer() }, quiet,
            context = Dispatchers.Unconfined, io = Dispatchers.Unconfined,
            sleepMinuteMs = 1, exitApp = { false },
        )
        var closed = 0
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> }, onClose = { closed++ }) } }
        model.setSleepTimer(30) // 30 ms
        waitUntil(timeoutMillis = 5_000) { closed > 0 }
        assertEquals(1, closed)
        model.dispose()
    }

    @Test
    fun theSleepTimerLeavesThePlayerFromTheQuestionToo() = runComposeUiTest {
        val series = listOf(episode("e1", number = 1, name = "One"), episode("e2", number = 2, name = "Two"))
        val player = FakeVideoPlayer()
        val model = PlayerModel(
            "e1", PlaybackResolver { id -> ResolvedPlayback(series.first { it.id == id }, PlaybackSource.Remote("http://h/v"), emptyList(), 0, "ms1") }, { player }, quiet,
            context = Dispatchers.Unconfined, io = Dispatchers.Unconfined, episodes = { _, _ -> series },
            sleepMinuteMs = 1, exitApp = { false }, afterEpisode = { AfterEpisode.Ask },
        )
        var closed = 0
        var pictures = 0
        setContent { JellyfinTheme { PlayerScreen(model, surface = { _, _ -> SideEffect { pictures++ } }, onClose = { closed++ }) } }
        waitForIdle()
        assertTrue(pictures > 0)
        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        onNodeWithTag("screen.nextQuestion").assertExists()
        val before = pictures
        model.setSleepTimer(30) // 30 ms
        waitUntil(timeoutMillis = 5_000) { closed > 0 }
        waitForIdle()
        assertEquals(1, closed)
        onNodeWithTag("screen.nextQuestion").assertExists()
        assertEquals(before, pictures) // the player didn't show again on the way out
        model.dispose()
    }
}

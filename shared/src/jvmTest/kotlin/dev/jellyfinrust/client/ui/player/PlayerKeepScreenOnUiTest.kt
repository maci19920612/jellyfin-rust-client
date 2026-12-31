package dev.jellyfinrust.client.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers

@OptIn(ExperimentalTestApi::class)
class PlayerKeepScreenOnUiTest {
    private val quiet = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) = Unit
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) = Unit
    }

    @Test
    fun shouldKeepScreenOnMatchesActivePlaybackStatesOnly() {
        val next = EpisodeLink("e2", "S1:E2 · Two")
        assertFalse(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Idle))))
        assertTrue(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Loading))))
        assertTrue(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Playing))))
        assertTrue(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Buffering))))
        assertFalse(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Paused))))
        assertFalse(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Ended))))
        assertFalse(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Error, error = "boom"))))
        assertFalse(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Playing), error = "boom")))
        assertFalse(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Playing), asksForNext = next)))
        assertFalse(shouldKeepScreenOn(PlayerUi(player = PlayerState(status = PlayerStatus.Loading), asksForNext = next)))
    }

    @Test
    fun playerScreenDrivesKeepScreenOnAcrossPlaybackStatesAndClose() = runComposeUiTest {
        val player = FakeVideoPlayer()
        val series = listOf(episode("e1", number = 1, name = "One"))
        val model = PlayerModel(
            "e1",
            { id -> ResolvedPlayback(series.first { it.id == id }, PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") },
            { player },
            quiet,
            context = Dispatchers.Unconfined,
            io = Dispatchers.Unconfined,
            episodes = { _, _ -> series },
        )
        val changes = mutableListOf<Boolean>()
        var open by mutableStateOf(true)
        setContent {
            JellyfinTheme {
                if (open) {
                    PlayerScreen(model, surface = { _, _ -> }, onClose = { open = false }, onKeepScreenOn = { changes += it })
                }
            }
        }
        waitForIdle()
        assertEquals(false, changes.last())

        player.state.value = PlayerState(status = PlayerStatus.Loading, durationMs = 60_000)
        waitForIdle()
        assertEquals(true, changes.last())

        val countAfterLoading = changes.size
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 1_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(countAfterLoading, changes.size) // stays on without duplicate calls

        player.state.value = PlayerState(status = PlayerStatus.Buffering, positionMs = 2_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(countAfterLoading, changes.size) // stays on without duplicate calls

        player.state.value = PlayerState(status = PlayerStatus.Paused, positionMs = 2_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(false, changes.last())

        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 3_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(true, changes.last())

        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(false, changes.last())

        // Playing again, then closing the player screen releases the wake lock on dispose.
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 10_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(true, changes.last())

        open = false
        waitForIdle()
        assertEquals(false, changes.last())
    }

    @Test
    fun playerScreenReleasesKeepScreenOnForErrorScreen() = runComposeUiTest {
        val player = FakeVideoPlayer()
        val series = listOf(episode("e1", number = 1, name = "One"))
        val model = PlayerModel(
            "e1",
            { id -> ResolvedPlayback(series.first { it.id == id }, PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") },
            { player },
            quiet,
            context = Dispatchers.Unconfined,
            io = Dispatchers.Unconfined,
            episodes = { _, _ -> series },
        )
        val changes = mutableListOf<Boolean>()
        setContent {
            JellyfinTheme {
                PlayerScreen(model, surface = { _, _ -> }, onClose = {}, onKeepScreenOn = { changes += it })
            }
        }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 1_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(true, changes.last())

        player.state.value = PlayerState(status = PlayerStatus.Error, error = "Decode failed")
        waitForIdle()
        assertEquals(false, changes.last())
        onNodeWithTag("player.error").assertIsDisplayed()

        // If playback recovers by itself (error clears), keepScreenOn turns back on.
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 2_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(true, changes.last())
    }

    @Test
    fun playerScreenStaysOffWhenUiErrorPersistsOverPlayingPlayerState() = runComposeUiTest {
        val player = FakeVideoPlayer()
        val model = PlayerModel(
            "e1",
            { throw RuntimeException("Couldn't load this item.") },
            { player },
            quiet,
            context = Dispatchers.Unconfined,
            io = Dispatchers.Unconfined,
        )
        val changes = mutableListOf<Boolean>()
        setContent {
            JellyfinTheme {
                PlayerScreen(model, surface = { _, _ -> }, onClose = {}, onKeepScreenOn = { changes += it })
            }
        }
        waitForIdle()
        onNodeWithTag("player.error").assertIsDisplayed()
        assertEquals(false, changes.last())

        // Even if the underlying player reports Playing while ui.error is still shown, keepScreenOn stays false.
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 1_000, durationMs = 60_000)
        waitForIdle()
        onNodeWithTag("player.error").assertIsDisplayed()
        assertEquals(false, changes.last())
    }

    @Test
    fun playerScreenReleasesDuringNextEpisodeQuestionAndReacquiresWhenPlayingNext() = runComposeUiTest {
        val player = FakeVideoPlayer()
        val series = listOf(episode("e1", number = 1, name = "One"), episode("e2", number = 2, name = "Two"))
        val model = PlayerModel(
            "e1",
            { id -> ResolvedPlayback(series.first { it.id == id }, PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") },
            { player },
            quiet,
            context = Dispatchers.Unconfined,
            io = Dispatchers.Unconfined,
            episodes = { _, _ -> series },
            afterEpisode = { AfterEpisode.Ask },
        )
        val changes = mutableListOf<Boolean>()
        setContent {
            JellyfinTheme {
                PlayerScreen(model, surface = { _, _ -> }, onClose = {}, onKeepScreenOn = { changes += it })
            }
        }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 5_000, durationMs = 60_000)
        waitForIdle()
        assertEquals(true, changes.last())

        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        waitForIdle()
        onNodeWithText("Play the next episode?").assertIsDisplayed()
        assertEquals(false, changes.last())

        onNodeWithTag("nextQuestion.play").performClick()
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 0, durationMs = 60_000)
        waitForIdle()
        assertEquals(true, changes.last())
    }
}

package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals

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
}

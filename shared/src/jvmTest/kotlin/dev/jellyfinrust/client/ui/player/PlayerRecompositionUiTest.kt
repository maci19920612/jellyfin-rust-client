package dev.jellyfinrust.client.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A position tick redraws the seek bar and the time texts, not the whole control bar: it runs twice a second on a slow tablet. */
@OptIn(ExperimentalTestApi::class)
class PlayerRecompositionUiTest {
    private val ui = PlayerUi(
        title = "T",
        player = PlayerState(status = PlayerStatus.Playing, positionMs = 0, durationMs = 600_000, volume = 80),
    )

    @AfterTest
    fun clearProbe() {
        composedProbe = null
    }

    @Test
    fun positionTicksUpdateTheTimesWithoutRecomposingTheControls() = runComposeUiTest {
        var composed = 0
        composedProbe = { composed++ }
        var position by mutableLongStateOf(0L)
        setContent {
            JellyfinTheme {
                PlayerControls(ui, onAction = {}, onSeekTo = {}, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {}, positionMs = { position })
            }
        }
        waitForIdle()
        onNodeWithTag("player.time").assertTextEquals("0:00")
        val before = composed
        repeat(5) {
            position += 1_000
            waitForIdle()
        }
        onNodeWithTag("player.time").assertTextEquals("0:05")
        onNodeWithTag("player.remaining").assertTextEquals("-9:55")
        assertEquals(before, composed, "the controls were not composed again by the ticks")
    }
}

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
import kotlin.test.assertTrue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
    fun theEndTimeFollowsThePositionAcrossAMinute() = runComposeUiTest {
        var position by mutableLongStateOf(0L)
        val now = 12 * 3_600_000L + 58 * 60_000L // 12:58:00 UTC, with 10:00 left: ends 13:08
        setContent {
            JellyfinTheme {
                Box(Modifier.width(1000.dp)) {
                    PlayerControls(ui, onAction = {}, onSeekTo = {}, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {}, now = { now }, positionMs = { position })
                }
            }
        }
        waitForIdle()
        val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
        onNodeWithTag("player.endsAt").assertTextEquals(endsAtLabel(now, 600_000, zone))
        position = 90_000 // 8:30 left: ends 13:06:30, a different minute
        waitForIdle()
        onNodeWithTag("player.endsAt").assertTextEquals(endsAtLabel(now, 510_000, zone))
    }

    @Test
    fun positionTicksUpdateTheTimesWithoutRecomposingTheControls() = runComposeUiTest {
        var composed = 0
        composedProbe = { composed++ }
        var position by mutableLongStateOf(0L)
        val now = 12 * 3_600_000L + 58 * 60_000L // 12:58:00 UTC
        setContent {
            JellyfinTheme {
                PlayerControls(ui, onAction = {}, onSeekTo = {}, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {}, now = { now }, positionMs = { position })
            }
        }
        waitForIdle()
        onNodeWithTag("player.time").assertTextEquals("0:00")
        val before = composed
        assertTrue(before > 0, "the probe fires for the first composition")
        repeat(5) {
            position += 1_000
            waitForIdle()
        }
        onNodeWithTag("player.time").assertTextEquals("0:05")
        onNodeWithTag("player.remaining").assertTextEquals("-9:55")
        onNodeWithTag("player.seek").assertSeekAt(5_000f, 600_000f)
        assertEquals(before, composed, "the controls were not composed again by the ticks")
    }
}

internal fun androidx.compose.ui.test.SemanticsNodeInteraction.assertSeekAt(value: Float, max: Float) {
    val info = fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo]
    assertEquals(value, info.current, "the seek bar's value")
    assertEquals(0f..max, info.range, "the seek bar's range")
}

package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.input.key.Key

/** What the user asked the player to do, from a key or a button. */
sealed interface PlayerAction {
    data object TogglePause : PlayerAction
    data class SeekBy(val ms: Long) : PlayerAction
    data class VolumeBy(val delta: Int) : PlayerAction
    data object ToggleMute : PlayerAction
    data object ToggleFullscreen : PlayerAction
    data object ExitFullscreen : PlayerAction
    data object PreviousEpisode : PlayerAction
    data object NextEpisode : PlayerAction
    /** Skips the segment that the button offers to skip; nothing without one. */
    data object SkipSegment : PlayerAction
    /** Back to where playback was before the automatic skip that the screen tells of. */
    data object UndoSkip : PlayerAction
    data object Close : PlayerAction
}

const val SEEK_STEP_MS = 10_000L
const val VOLUME_STEP = 5

/** Space plays or pauses, ←/→ seek 10 s, ↑/↓ change the volume, F toggles fullscreen, Shift+N and Shift+P go to the next and previous episode, S skips the intro or credits, Esc leaves fullscreen or the player. */
fun playerKeyAction(key: Key, isFullscreen: Boolean, shift: Boolean = false): PlayerAction? = when (key) {
    Key.N -> if (shift) PlayerAction.NextEpisode else null
    Key.P -> if (shift) PlayerAction.PreviousEpisode else null
    Key.Spacebar -> PlayerAction.TogglePause
    Key.DirectionLeft -> PlayerAction.SeekBy(-SEEK_STEP_MS)
    Key.DirectionRight -> PlayerAction.SeekBy(SEEK_STEP_MS)
    Key.DirectionUp -> PlayerAction.VolumeBy(VOLUME_STEP)
    Key.DirectionDown -> PlayerAction.VolumeBy(-VOLUME_STEP)
    Key.F -> PlayerAction.ToggleFullscreen
    Key.S -> PlayerAction.SkipSegment
    Key.Escape -> if (isFullscreen) PlayerAction.ExitFullscreen else PlayerAction.Close
    else -> null
}

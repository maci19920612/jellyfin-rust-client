package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.Artwork
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.ui.details.episodeLabel

/** The two lines the system's media controls show for [item]: an episode under its series, a film alone. */
fun nowPlayingTitles(item: BaseItemDto): Pair<String, String?> =
    if (item.type == "Episode" && !item.seriesName.isNullOrEmpty()) episodeLabel(item) to item.seriesName else item.name to null

/**
 * The player's state as the system's media controls show it. [failed]: the player screen shows an
 * error. [starting]: a stream is being asked for (another episode, or this one again from another
 * place), whatever the player still says of the last one. [continues]: playback goes on by itself
 * after the end (the next episode follows, or is being looked up), so the end is not the end of the playback.
 */
fun nowPlaying(
    item: BaseItemDto,
    artwork: Artwork?,
    state: PlayerState,
    failed: Boolean,
    starting: Boolean,
    hasPrevious: Boolean,
    hasNext: Boolean,
    continues: Boolean,
): NowPlaying {
    val (title, subtitle) = nowPlayingTitles(item)
    val status = when {
        failed -> NowPlayingStatus.Paused
        starting -> NowPlayingStatus.Loading
        // Held back for a phone call: the position stands still, and it plays on by itself.
        state.status == PlayerStatus.Playing -> if (state.waitsForSound) NowPlayingStatus.Loading else NowPlayingStatus.Playing
        state.status == PlayerStatus.Paused || state.status == PlayerStatus.Error -> NowPlayingStatus.Paused
        state.status == PlayerStatus.Ended -> if (continues) NowPlayingStatus.Loading else NowPlayingStatus.Ended
        else -> NowPlayingStatus.Loading
    }
    return NowPlaying(title, subtitle, artwork, status, state.positionMs.coerceAtLeast(0), state.durationMs.coerceAtLeast(0), hasPrevious, hasNext)
}

/**
 * What a command from the system's media controls does in the player: the action of the button on
 * screen that does the same, so both go one way. Null when it does nothing in this [status] (a
 * "play" while playing), and for [RemoteCommand.SeekTo], which is the seek bar's and no button's.
 */
fun remotePlayerAction(command: RemoteCommand, status: PlayerStatus): PlayerAction? = when (command) {
    RemoteCommand.Play -> PlayerAction.TogglePause.takeIf { status == PlayerStatus.Paused || status == PlayerStatus.Ended }
    RemoteCommand.Pause -> PlayerAction.TogglePause.takeIf { status == PlayerStatus.Playing || status == PlayerStatus.Buffering }
    RemoteCommand.TogglePause -> PlayerAction.TogglePause
    is RemoteCommand.SeekBy -> PlayerAction.SeekBy(command.ms)
    is RemoteCommand.SeekTo -> null
    RemoteCommand.Next -> PlayerAction.NextEpisode
    RemoteCommand.Previous -> PlayerAction.PreviousEpisode
    RemoteCommand.Stop, is RemoteCommand.TakenOver -> PlayerAction.Close
}

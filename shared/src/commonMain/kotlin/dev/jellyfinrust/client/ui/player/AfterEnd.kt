package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.settings.AfterEpisode

/** What the player knows of the episode after the playing one. */
sealed interface NextEpisode {
    /** It is being looked up, for the first time or again (the connection changed). */
    data object LookingUp : NextEpisode

    /** The lookup failed: there may be one. */
    data object Unknown : NextEpisode

    /** The lookup's answer; null when none follows, as for a film. */
    data class Found(val link: EpisodeLink?) : NextEpisode
}

/** What the player does when what it played has come to its end. */
sealed interface AfterEnd {
    data class PlayNext(val link: EpisodeLink) : AfterEnd

    /** Stop, and ask the user whether the next episode plays or the player closes. */
    data class Ask(val link: EpisodeLink) : AfterEnd

    /** Stay, and ask again when the lookup that is on its way has an answer. */
    data object Wait : AfterEnd

    /** Make the lookup again, and stay until it has an answer. */
    data object LookUpAgain : AfterEnd

    /** Nothing is left to play, or the user wants no more than the one: the player closes. */
    data object Leave : AfterEnd

    /** Nothing plays by itself, but this was no real end: the player stays where it stopped, for the user to seek back or leave. */
    data object Stay : AfterEnd
}

/** Whether something happens by itself after the end: playback goes on, or a lookup is waited for. */
val AfterEnd.goesOn: Boolean get() = this is AfterEnd.PlayNext || this == AfterEnd.Wait || this == AfterEnd.LookUpAgain

/**
 * What happens at the end of a playback, on screen and in the background alike: [setting] says what
 * an episode that follows does, and with none the player is left. With [AfterEpisode.Exit] it is left
 * without looking for one. Otherwise it is never left because the answer is not there yet.
 * A lookup that failed is made once more ([retried]: that was done), since the server may be
 * back; if that fails too, there is nothing to play. [cutShort] (see [endedShort]): only a next
 * episode that is known already plays, when it plays by itself. Else the player stays, and nobody is put out of the middle of
 * a film without a word.
 */
fun afterEnd(next: NextEpisode, retried: Boolean, cutShort: Boolean, setting: AfterEpisode): AfterEnd = when {
    next is NextEpisode.Found && next.link != null && setting == AfterEpisode.PlayNext -> AfterEnd.PlayNext(next.link)
    cutShort -> AfterEnd.Stay
    setting == AfterEpisode.Exit -> AfterEnd.Leave
    next is NextEpisode.Found && next.link != null -> AfterEnd.Ask(next.link)
    next == NextEpisode.LookingUp -> AfterEnd.Wait
    next == NextEpisode.Unknown && !retried -> AfterEnd.LookUpAgain
    else -> AfterEnd.Leave
}

/**
 * Whether what ended at [positionMs] was probably stopped in the middle (a lost connection), for a player
 * that can't tell ([dev.jellyfinrust.client.playback.VideoPlayer.endsWhenCutOff]): it stopped before
 * nine tenths of its length, from where on an item counts as watched.
 */
fun endedShort(positionMs: Long, durationMs: Long): Boolean = durationMs > 0 && positionMs * 10 < durationMs * 9

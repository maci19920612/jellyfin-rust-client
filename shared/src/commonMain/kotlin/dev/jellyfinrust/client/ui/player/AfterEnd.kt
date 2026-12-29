package dev.jellyfinrust.client.ui.player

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

    /** Stay, and ask again when the lookup that is on its way has an answer. */
    data object Wait : AfterEnd

    /** Make the lookup again, and stay until it has an answer. */
    data object LookUpAgain : AfterEnd

    /** Nothing is left to play: the player closes. */
    data object Leave : AfterEnd

    /** Nothing is known to follow, but this was no real end: the player stays where it stopped, for the user to seek back or leave. */
    data object Stay : AfterEnd
}

/** Whether playback goes on by itself, or may once a lookup has its answer. */
val AfterEnd.goesOn: Boolean get() = this != AfterEnd.Leave && this != AfterEnd.Stay

/**
 * What happens at the end of a playback, on screen and in the background alike: the next episode
 * plays, and with none the player is left. It is never left because the answer is not there yet.
 * A lookup that failed is made once more ([retried]: that was done), since the server may be
 * back; if that fails too, there is nothing to play. [cutShort] (see [endedShort]): only a next
 * episode that is known already plays. Else the player stays, and nobody is put out of the middle of
 * a film without a word.
 */
fun afterEnd(next: NextEpisode, retried: Boolean, cutShort: Boolean): AfterEnd = when {
    next is NextEpisode.Found && next.link != null -> AfterEnd.PlayNext(next.link)
    cutShort -> AfterEnd.Stay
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

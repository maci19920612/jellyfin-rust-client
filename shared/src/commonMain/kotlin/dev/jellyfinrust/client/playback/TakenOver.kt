package dev.jellyfinrust.client.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The device that took a playback over, as the server names it; what it didn't say is null. */
data class TakenOverBy(val deviceName: String? = null, val client: String? = null)

/** A playback of this device that goes on elsewhere; [title] is null when it isn't known. */
data class TakenOver(val title: String?, val by: TakenOverBy)

/**
 * The last playback that another device took from this one, until the user has read it, starts something else or signs out.
 * It outlives the player, which is left at that moment, and the window: the user may not be looking when it happens.
 */
class TakenOverNotice {
    private val shown = MutableStateFlow<TakenOver?>(null)
    val current: StateFlow<TakenOver?> = shown.asStateFlow()

    fun show(playback: TakenOver) {
        shown.value = playback
    }

    fun dismiss() {
        shown.value = null
    }
}

/** “Film” is now playing on Living Room TV (Jellyfin Web). */
fun takenOverText(playback: TakenOver): String {
    val what = playback.title.short()?.let { "“$it”" } ?: "The video"
    val client = playback.by.client.short()?.let { " ($it)" }.orEmpty()
    return "$what is now playing on ${playback.by.deviceName.short() ?: "another device"}$client."
}

/** On one line and cut to a readable length: other clients name themselves as they like. Null for nothing. */
private fun String?.short(): String? {
    val line = this?.trim()?.replace(SPACES, " ")?.ifEmpty { null } ?: return null
    return if (line.length <= MAX_NAME) line else line.take(MAX_NAME - 1).trimEnd() + "…"
}

private val SPACES = Regex("\\s+")
private const val MAX_NAME = 60

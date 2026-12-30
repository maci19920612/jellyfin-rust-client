package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.SessionInfoDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

/** What another device of the user plays, as it last told the server. */
data class RemotePlayback(
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val item: BaseItemDto,
    val positionMs: Long,
    val paused: Boolean,
    /** The tracks in use, as the server's stream indexes; null when the device didn't say. A negative subtitle is off. */
    val audioStreamIndex: Int?,
    val subtitleStreamIndex: Int?,
    /** The version of the item that plays, which the stream indexes are of. */
    val mediaSourceId: String?,
    /** The server's time of the device's last report: another one means it reported again. */
    val reportedAt: String?,
)

/** The videos that play in the [userId]'s sessions on other devices than [deviceId]. An admin is given every user's sessions. */
fun playingElsewhere(sessions: List<SessionInfoDto>, userId: String, deviceId: String): List<RemotePlayback> = sessions.mapNotNull { s ->
    val item = s.nowPlayingItem ?: return@mapNotNull null
    if (s.id.isEmpty() || !sameId(s.userId, userId) || s.deviceId == deviceId || item.type !in VIDEO_TYPES) return@mapNotNull null
    val state = s.playState
    RemotePlayback(
        sessionId = s.id,
        deviceId = s.deviceId,
        deviceName = s.deviceName,
        item = item,
        positionMs = ((state?.positionTicks ?: 0) / TICKS_PER_MS).coerceAtLeast(0),
        paused = state?.isPaused == true,
        audioStreamIndex = state?.audioStreamIndex?.takeIf { it >= 0 }, // some clients say -1 for "not known"
        subtitleStreamIndex = state?.subtitleStreamIndex,
        mediaSourceId = state?.mediaSourceId,
        reportedAt = s.lastPlaybackCheckIn,
    )
}

/** Whether a command may reach the session; false only when the server says that it can't. */
private fun SessionInfoDto.mayHearCommands() =
    supportsRemoteControl == true || supportsMediaControl == true || (supportsRemoteControl == null && supportsMediaControl == null)

/** Servers write the same id with or without dashes. */
private fun sameId(a: String, b: String) = a.replace("-", "").equals(b.replace("-", ""), ignoreCase = true)

private val VIDEO_TYPES = setOf("Movie", "Episode", "Video")
private const val TICKS_PER_MS = 10_000L

/**
 * Moves a playback from another device to this one, with Jellyfin's own calls: the session list
 * and the playback commands.
 */
class PlaybackTransfer(
    /** The sessions of one device, or of all of them. */
    private val sessions: suspend (deviceId: String?) -> List<SessionInfoDto>,
    /** Sends a session one of Jellyfin's `PlaystateCommand`s. */
    private val command: suspend (sessionId: String, command: String) -> Unit,
    private val userId: () -> String?,
    private val deviceId: String,
    /** Holds a connection that gives the sessions of all devices at once and after every change, until it ends or fails. */
    private val listen: suspend (onOpen: () -> Unit, onSessions: suspend (List<SessionInfoDto>) -> Unit) -> Unit = { _, _ -> },
    /** Where the connection's messages are read: not on the thread that draws. */
    reading: CoroutineContext = Dispatchers.Default,
) {
    /** What was taken over last from each session, as it stood then, by session id. */
    private val taken = mutableMapOf<String, RemotePlayback>()

    /**
     * What plays on the user's other devices now. Without what was taken over and still stands there as it did: the
     * device is gone, or a paused player that takes no commands (the server's web client, which goes on reporting its
     * pause). Going back to it would be going back in the item.
     */
    suspend fun elsewhere(): List<RemotePlayback> = ofUser(sessions(null)).filter(::offered)

    /**
     * [elsewhere] as the server tells it, at once and after every change, over a connection held for as long as this is
     * collected; null each time that connection has ended or couldn't be made. It is then made again, after a growing wait.
     */
    val changes: Flow<List<RemotePlayback>?> = fromSocket<List<RemotePlayback>?> { onOpen, onMessage ->
        try {
            listen(onOpen) { onMessage(ofUser(it)) }
        } finally {
            onMessage(null)
        }
    }.conflate().flowOn(reading).map { it?.filter(::offered) }

    private fun offered(now: RemotePlayback): Boolean {
        val then = taken[now.sessionId] ?: return true
        val standsStill = now.paused && now.item.id == then.item.id && abs(now.positionMs - then.positionMs) < SAME_PLACE_MS
        return now.reportedAt != then.reportedAt && !standsStill
    }

    private fun ofUser(sessions: List<SessionInfoDto>): List<RemotePlayback> =
        userId()?.let { playingElsewhere(sessions, it, deviceId) }.orEmpty()

    /**
     * Stops [offered] on its device and answers what to play here, from the position it had there
     * at that moment: the device is asked to pause first, and reports where it is. When it can't
     * (the server has no connection to it, or knows no commands) that is its last report, at once, and when it
     * doesn't answer, after a wait. The time since that report is not added: a device that is gone looks the same
     * as one that plays on, and a few seconds seen twice are better than some never seen.
     * It may play something else by now than when it was offered: then that.
     * Null when it plays nothing any more, or stopped by itself meanwhile: the server has its last position.
     */
    suspend fun takeOver(offered: RemotePlayback): RemotePlayback? {
        var hears = true
        suspend fun now(): RemotePlayback? {
            val session = sessions(offered.deviceId).filter { it.id == offered.sessionId }
            hears = session.any { it.mayHearCommands() }
            return ofUser(session).firstOrNull()
        }
        var before: RemotePlayback? = offered
        // It may be between two episodes, or starting its stream afresh: then it plays again in a moment. Not without a
        // connection, which a player keeps meanwhile.
        waitFor(BETWEEN_WAIT_MS) {
            before = try {
                now()
            } catch (_: ApiException) {
                offered
            }
            before != null || !hears
        }
        val first = before
        if (first == null) {
            // Asked all the same: it may take longer to go on, and both would play.
            send(offered, "Stop")
            return null
        }
        if (!hears) {
            // The server keeps the stop for a device that connects again.
            send(first, "Stop")
            taken[first.sessionId] = first
            return first
        }
        if (!send(first, "Pause")) {
            taken[first.sessionId] = first
            return first
        }
        var last: RemotePlayback? = first
        var absent = 0
        val answered = waitFor(PAUSE_WAIT_MS) {
            val state = now()
            if (state == null) {
                // Over, or between two streams, where it can't pause.
                last = null
                ++absent * POLL_MS >= BETWEEN_WAIT_MS || !hears
            } else {
                if (absent > 0) send(state, "Pause")
                absent = 0
                last = state
                !hears || (state.paused && state.reportedAt != first.reportedAt)
            }
        }
        // Also when it didn't answer: it may be late, or be away and hear of it when it is back.
        val stopping = send(first, "Stop")
        taken[first.sessionId] = last ?: first
        // Its last report goes first, and playback here is reported after it; a transcode of it ends with that report, and
        // the server may not have room for another before. It is paused, so nothing plays twice. A device that doesn't answer isn't waited for again.
        if (answered && hears && stopping) waitFor(STOP_WAIT_MS) { now() == null }
        return last
    }

    /** False when the server has no such command; true also when it is not known whether it arrived. */
    private suspend fun send(to: RemotePlayback, name: String): Boolean = try {
        command(to.sessionId, name)
        true
    } catch (_: ApiException.NotFound) {
        false
    } catch (e: ApiException) {
        (e as? ApiException.Http)?.status !in NO_SUCH_COMMAND
    }

    /** Asks for [done] until it is true; false after [timeoutMs]. */
    private suspend fun waitFor(timeoutMs: Long, done: suspend () -> Boolean): Boolean = withTimeoutOrNull(timeoutMs) {
        while (true) {
            val yes = try {
                done()
            } catch (_: ApiException) {
                false
            }
            if (yes) break
            delay(POLL_MS)
        }
    } != null

    private companion object {
        /** Method not allowed, not implemented. */
        val NO_SUCH_COMMAND = setOf(405, 501)

        const val BETWEEN_WAIT_MS = 1_500L

        /** How long a connected device has to say where it is: a few round trips on a slow network. The user waits for it if it is gone without a word. */
        const val PAUSE_WAIT_MS = 2_000L
        const val STOP_WAIT_MS = 2_000L
        const val POLL_MS = 250L
        const val SAME_PLACE_MS = 1_000L
    }
}

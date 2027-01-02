package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.Credentials
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.PlaybackReport
import dev.jellyfinrust.client.data.Connectivity
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.credentials
import dev.jellyfinrust.client.data.db.PlaybackPositionDao
import dev.jellyfinrust.client.data.db.PlaybackPositionEntity
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** What the player screen tells about a playback. */
interface PlaybackReporting {
    /** [startPositionMs] is where playback starts: a resume point, or 0. */
    fun begin(
        item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long,
        playMethod: PlayMethod = PlayMethod.DirectPlay,
        /** The server's id of the play (a transcode's URL has it); null: a new one is made. */
        playSessionId: String? = null,
    )
    /**
     * The tracks in use, as the server's stream indexes (a subtitle of -1 is off; null: not known), which every report made
     * from now on carries. Tell them before a report.
     */
    fun tracks(audio: Int?, subtitle: Int?) = Unit
    fun progress(positionMs: Long, durationMs: Long, paused: Boolean)
    fun end(positionMs: Long, durationMs: Long, ended: Boolean)
}

/**
 * Reports playback to the server (start, progress, stop), and, for downloaded items,
 * stores the position locally so it survives being offline. Reports run in order on [queue], which
 * outlives the player screen, so the stop report isn't cut off when the screen closes. Server
 * failures are swallowed: a missed report must never stop playback.
 */
class PlaybackReporter(
    private val api: JellyfinApi,
    private val positions: PlaybackPositionDao,
    private val connectivity: Connectivity,
    private val session: () -> Session?,
    private val clock: () -> Long,
    private val queue: ReportQueue,
    /** Where a playback notes what it changes, so screens refresh just those items. */
    private val changes: WatchStateChanges,
) : PlaybackReporting {
    private class Playback(
        val itemId: String,
        /** The items whose watch state it changes. */
        val changed: List<String>,
        val mediaSourceId: String?,
        val storeLocally: Boolean,
        val playSessionId: String,
        val playMethod: PlayMethod,
        val serverId: String,
        val userId: String,
        val runtimeMs: Long,
        /** Reports go out as the session the playback started in, even after a sign-out cleared it. */
        val credentials: Credentials,
    ) {
        /** Where it was last reported paused, and when: a stop there later says nothing newer. */
        var pausedAt: Pair<Long, Long>? = null

        lateinit var start: PlaybackReport

        /** The server took the start report. */
        @Volatile
        var started = false

        /** How often the start report got no answer in time: the server may have it, or was never reached. */
        @Volatile
        var startsUnanswered = 0
    }

    private var current: Playback? = null
    private var audio: Int? = null
    private var subtitle: Int? = null

    override fun tracks(audio: Int?, subtitle: Int?) {
        this.audio = audio
        this.subtitle = subtitle
    }

    @OptIn(ExperimentalUuidApi::class)
    override fun begin(
        item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long,
        playMethod: PlayMethod, playSessionId: String?,
    ) {
        val s = session() ?: return
        val playback = Playback(
            item.id, listOfNotNull(item.id, item.seriesId), // a series poster shows its unplayed count
            mediaSourceId, storeLocally, playSessionId ?: Uuid.random().toHexString(), playMethod, s.serverId, s.userId,
            (item.runTimeTicks ?: 0) / TICKS_PER_MS, s.credentials(),
        )
        current = playback
        changes.record(playback.changed)
        // The resume point, not where playback opens (a restart opens at 0): if nothing follows (the app
        // dies), a server's idle-session cleanup may store this position.
        playback.start = playback.report(startPositionMs, paused = false, stopping = false)
        queue.enqueue(playback) { sendStart(playback) }
    }

    override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) {
        val playback = current ?: return
        val at = playback.reachedAt(positionMs)
        playback.pausedAt = if (paused) positionMs to at else null
        val report = playback.report(positionMs, paused, stopping = false)
        // A newer progress report replaces one still waiting for a stalled server.
        queue.enqueue(playback, replaceable = true) {
            // A download playing offline in the background: the local copy is enough until the server is found again. A stream is
            // always reported, as it may play while Connectivity still says Offline.
            val waits = playback.storeLocally && connectivity.sparing
            if (!waits) sendStart(playback)
            val synced = !waits && send { api.reportProgress(report, playback.credentials) }
            store(playback, positionMs, durationMs, ended = false, synced = synced, at = at)
        }
    }

    override fun end(positionMs: Long, durationMs: Long, ended: Boolean) {
        val playback = current ?: return
        current = null
        val at = if (ended) clock() else playback.reachedAt(positionMs)
        val report = playback.report(positionMs, paused = false, stopping = true)
        // Again: what a screen loaded while this played has the watch state of that moment.
        changes.record(playback.changed)
        // Takes the place of a progress report still waiting; it carries the newer position.
        queue.enqueue(playback) {
            sendStart(playback)
            val synced = send { api.reportStopped(report, playback.credentials) }
            store(playback, positionMs, durationMs, ended = ended, synced = synced, at = at)
        }
    }

    /** Waits until every report so far has been handled. */
    suspend fun flush() = queue.flush()

    /**
     * Waits until the server has the start of what plays (see [sendStart]), sending it again if it failed; false when it fails again.
     * After three that got no answer in time it is taken to have it.
     */
    suspend fun awaitStart(): Boolean {
        val playback = current
        if (playback == null || playback.startsUnanswered >= MAX_UNANSWERED) return true
        if (!playback.started) queue.enqueue { sendStart(playback, evenIfUnanswered = true) }
        queue.flush()
        return playback.started
    }

    /**
     * Sends the start report, also again before a later report when it failed (the server was away): without it the server
     * takes the later ones for the playback before, which it may have asked to stop. One that got no answer in time is
     * repeated only when [evenIfUnanswered]: a slow server would count the playback again with every report.
     */
    private suspend fun sendStart(playback: Playback, evenIfUnanswered: Boolean = false) {
        if (playback.started || (playback.startsUnanswered > 0 && !evenIfUnanswered)) return
        send {
            try {
                api.reportStart(playback.start, playback.credentials)
                playback.started = true
            } catch (e: ApiException.Network) {
                if (e.cause is HttpRequestTimeoutException) playback.startsUnanswered++
                throw e
            }
        }
    }

    /**
     * True when the server took the report. Every report that gets here is tried, whatever [connectivity] says:
     * the stream doesn't go through it, so it can still read Offline after the server is back. A
     * success marks the server Online, a network failure re-probes. When it fails, a downloaded
     * item's local copy stays unsynced; the progress sync (Task 14) sends it later. Any failure is
     * swallowed: it must not stop playback or the local copy.
     */
    private suspend fun send(call: suspend () -> Unit): Boolean {
        return try {
            connectivity.guard { call() }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e !is ApiException) println("Playback report failed: $e")
            false
        }
    }

    /**
     * When playback got to [positionMs]: when it was paused, if it still stands there (mpv says that it is paused up to 250 ms
     * before it says where exactly). So a player left paused doesn't
     * pass its old position off as newer than where another device played on to meanwhile.
     */
    private fun Playback.reachedAt(positionMs: Long): Long = pausedAt?.takeIf { abs(it.first - positionMs) < SAME_PLACE_MS }?.second ?: clock()

    private suspend fun store(playback: Playback, positionMs: Long, durationMs: Long, ended: Boolean, synced: Boolean, at: Long) {
        if (!playback.storeLocally) return
        val duration = durationMs.takeIf { it > 0 } ?: playback.runtimeMs
        val played = ended || (duration > 0 && positionMs * 10 >= duration * 9)
        try {
            positions.upsert(
                PlaybackPositionEntity(
                    serverId = playback.serverId,
                    userId = playback.userId,
                    itemId = playback.itemId,
                    // A finished item starts over next time, as the server resets it when it marks it played.
                    positionTicks = if (played) 0 else positionMs * TICKS_PER_MS,
                    played = played,
                    updatedAt = at,
                    synced = synced,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("Couldn't store the playback position: ${e.message}")
        }
    }

    /**
     * rust-impl ends the transcode of the play session a Start or Progress report names, so only the Stopped report
     * carries it (as jf-web does): the transcode lives while playback does and ends with it.
     */
    private fun Playback.report(positionMs: Long, paused: Boolean, stopping: Boolean) = PlaybackReport(
        itemId = itemId,
        mediaSourceId = mediaSourceId,
        positionTicks = positionMs * TICKS_PER_MS,
        isPaused = paused,
        playSessionId = if (stopping) playSessionId else null,
        playMethod = playMethod.wire,
        audioStreamIndex = audio,
        subtitleStreamIndex = subtitle,
    )

    private companion object {
        const val TICKS_PER_MS = 10_000L
        const val MAX_UNANSWERED = 3
        const val SAME_PLACE_MS = 1_000L
    }
}

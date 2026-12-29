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
import kotlinx.coroutines.CancellationException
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
    )

    private var current: Playback? = null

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
        queue.enqueue(playback) { send { api.reportStart(playback.report(startPositionMs, paused = false, stopping = false), playback.credentials) } }
    }

    override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) {
        val playback = current ?: return
        // A newer progress report replaces one still waiting for a stalled server.
        queue.enqueue(playback, replaceable = true) {
            val synced = send { api.reportProgress(playback.report(positionMs, paused, stopping = false), playback.credentials) }
            store(playback, positionMs, durationMs, ended = false, synced = synced)
        }
    }

    override fun end(positionMs: Long, durationMs: Long, ended: Boolean) {
        val playback = current ?: return
        current = null
        // Again: what a screen loaded while this played has the watch state of that moment.
        changes.record(playback.changed)
        // Takes the place of a progress report still waiting; it carries the newer position.
        queue.enqueue(playback) {
            val synced = send { api.reportStopped(playback.report(positionMs, paused = false, stopping = true), playback.credentials) }
            store(playback, positionMs, durationMs, ended = ended, synced = synced)
        }
    }

    /** Waits until every report so far has been handled. */
    suspend fun flush() = queue.flush()


    /**
     * True when the server took the report. Every report is tried, whatever [connectivity] says:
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

    private suspend fun store(playback: Playback, positionMs: Long, durationMs: Long, ended: Boolean, synced: Boolean) {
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
                    updatedAt = clock(),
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
    )

    private companion object {
        const val TICKS_PER_MS = 10_000L
    }
}

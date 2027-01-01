package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.MediaSegmentDto
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.api.authorizationHeader
import dev.jellyfinrust.client.api.isDownloadable
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.db.ActiveDownload
import dev.jellyfinrust.client.data.db.DownloadDao
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.data.db.OfflineContainerDao
import dev.jellyfinrust.client.data.db.OfflineContainerEntity
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.Owner
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.io.files.FileSystem
import kotlinx.io.files.Path
import kotlinx.serialization.Serializable
import kotlin.coroutines.CoroutineContext

/**
 * What a download row stores as metadata: the item without its media sources (they are large and
 * go stale), the source that was downloaded, its external subtitles (to fetch), and all its audio
 * and subtitle streams (to name the player's tracks as the server does, offline too; rows saved
 * before this have none). The segments (intro, credits...) are those of that source, to skip them offline; rows
 * saved before this have none until they are played with the server there ([DownloadManager.refreshSegments]).
 */
@Serializable
data class StoredItem(
    val item: BaseItemDto,
    val mediaSourceId: String?,
    val subtitles: List<MediaStream>,
    val streams: List<MediaStream> = emptyList(),
    val segments: List<MediaSegmentDto> = emptyList(),
)

data class ExternalSubtitle(val index: Int, val path: String, val language: String?, val title: String?)

/** A finished download on disk, ready to play without the server. */
data class LocalMedia(
    val path: String,
    val item: BaseItemDto,
    val subtitles: List<ExternalSubtitle>,
    /** The audio and subtitle streams saved with the download; empty for one saved before they were. */
    val streams: List<MediaStream> = emptyList(),
    /** The segments saved with the download, as the server last gave them. */
    val segments: List<MediaSegmentDto> = emptyList(),
)

/** The current user's downloads, for the Downloads screen. */
interface DownloadsSource {
    fun downloads(): Flow<List<DownloadEntity>>
    fun containers(): Flow<List<OfflineContainerEntity>>

    /** The saved poster of [itemId] for the current user, or null. Reads the disk: call it off the UI thread. */
    fun localImage(itemId: String): String?
}

/** What the download buttons do. */
interface DownloadControls {
    suspend fun requestItem(itemId: String)
    suspend fun requestSeason(seriesId: String, seasonId: String)
    suspend fun requestSeries(seriesId: String)
    suspend fun pause(itemId: String)
    suspend fun resume(itemId: String)
    /** Deletes a download that isn't finished; one that has finished by now stays: a late press must not cost the file. */
    suspend fun cancel(itemId: String)

    /** Deletes a download, a finished one too. */
    suspend fun delete(itemId: String)

    /**
     * Deletes each of [itemIds] for the account signed in when it is called, even if another signs in
     * meanwhile, going on past one that fails; then throws [DownloadsNotDeleted] if any did.
     */
    suspend fun deleteItems(itemIds: List<String>)
    suspend fun deleteSeries(seriesId: String)
}

/** [DownloadControls.deleteItems] couldn't delete [failed] of its [total] downloads; [cause] is the first failure. */
class DownloadsNotDeleted(val failed: Int, val total: Int, cause: Exception) :
    Exception("Couldn't delete $failed of $total downloads: ${cause.message ?: cause}", cause)

/**
 * The download queue. One worker takes the current user's queued rows in order, one at a time,
 * and streams each to a `.part` file that becomes the media file only once it is complete.
 * Everything is keyed by the session's server and user: another user never sees, plays or
 * deletes these rows or files. Pause, delete and a session change stop the running transfer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadManager(
    private val scope: CoroutineScope,
    private val dao: DownloadDao,
    private val containers: OfflineContainerDao,
    private val api: JellyfinApi,
    private val transfer: FileTransfer,
    private val assets: DownloadAssets,
    private val dirs: AppDirs,
    private val fs: FileSystem,
    private val freeBytes: (Path) -> Long,
    private val session: StateFlow<Session?>,
    private val clientInfo: ClientInfo,
    private val clock: () -> Long,
    /** The stream rejected this token (API calls report theirs through JellyfinApi): sign out. */
    private val onUnauthorized: suspend (token: String) -> Unit = {},
    /**
     * After a download's retries: false at once if the server answers (the problem is this download's),
     * else waits until it answers again and returns true.
     */
    private val waitForServer: suspend () -> Boolean = { false },
    /** A download has finished, or failed for good. */
    private val onEnded: (DownloadEnded) -> Unit = {},
    /** The first bytes of a connection have arrived. */
    private val onProgressed: () -> Unit = {},
    private val retryDelaysMs: List<Long> = listOf(2_000, 10_000, 30_000),
    private val progressIntervalMs: Long = 500,
    private val ioContext: CoroutineContext = Dispatchers.IO,
) : DownloadsSource, DownloadControls {
    private class Running(val owner: Owner, val itemId: String, val job: Job)
    private data class ItemKey(val owner: Owner, val itemId: String)

    /** Guards row state changes against the running transfer, [running] and [deleting]. */
    private val mutex = Mutex()
    private var running: Running? = null

    /** Items whose delete is removing files; the worker doesn't start them until it is done. */
    private val deleting = mutableMapOf<ItemKey, Int>()

    /** Counts finished deletes, for a request waiting on one. */
    private val deletesDone = MutableStateFlow(0L)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var started = false

    /** While true nothing is transferred: the system has taken back the app's time in the background. */
    private val held = MutableStateFlow(false)

    /** How many requests are asking the server right now, before their downloads are in the queue. */
    private val requests = MutableStateFlow(0)

    /** The queue of a transfer that runs ahead has changed: see [fetchAssetsAhead]. */
    private val assetsAhead = Channel<Unit>(Channel.CONFLATED)

    /** One fetch of posters and subtitles at a time: two of the same item would write the same files. */
    private val fetchingAssets = Mutex()

    /** One [prepareNext] at a time, so that the last one's answer is what stays. */
    private val preparing = Mutex()

    private val owner: Flow<Owner?> = session.map { it?.owner() }.distinctUntilChanged()

    /** The current user's downloads, in queue order within each series. */
    override fun downloads(): Flow<List<DownloadEntity>> =
        owner.flatMapLatest { o -> if (o == null) flowOf(emptyList()) else dao.observeForUser(o.serverId, o.userId) }

    /** The current user's offline series and seasons. */
    override fun containers(): Flow<List<OfflineContainerEntity>> =
        owner.flatMapLatest { o -> if (o == null) flowOf(emptyList()) else containers.observeForUser(o.serverId, o.userId) }

    /** The current user's running and queued downloads. */
    private fun active(): Flow<List<ActiveDownload>> =
        owner.flatMapLatest { o -> if (o == null) flowOf(emptyList()) else dao.observeActive(o.serverId, o.userId) }

    fun observe(itemId: String): Flow<DownloadEntity?> =
        owner.flatMapLatest { o -> if (o == null) flowOf(null) else dao.observe(o.serverId, o.userId, itemId) }

    /**
     * What the queue is doing, for a notification; null when there is nothing to do, once that has lasted a
     * moment: a request is over just before its downloads are seen in the queue, and the platform must not
     * take that for the end.
     */
    val status: Flow<DownloadStatus?> =
        combine(active(), requests) { rows, requesting -> downloadStatus(rows, requesting > 0) }
            .distinctUntilChanged()
            .transformLatest {
                if (it == null) delay(END_MS)
                emit(it)
            }
            .distinctUntilChanged()

    override fun localImage(itemId: String): String? {
        val o = currentOwner() ?: return null
        val file = try {
            dirs.imageFile(o, itemId)
        } catch (_: IllegalArgumentException) {
            return null // not an id this app ever saved a file for
        }
        return file.takeIf(::onDisk)?.toString()
    }

    /** Recovers rows a quit cut off, notices files that have gone, then runs the worker. */
    fun start() {
        if (started) return
        started = true
        scope.launch(ioContext) {
            keepGoing("Couldn't recover the download queue") {
                dao.resetDownloading()
                markMissingFiles()
            }
            var last = session.value
            launch {
                session.collect { current ->
                    if (current != last) {
                        last = current
                        keepGoing("Couldn't stop the download for the new session") { onSessionChanged() }
                    }
                }
            }
            launch { held.collect { if (it) keepGoing("Couldn't hold the download") { stopWhileHeld() } } }
            if (transfer.runsAhead) launch {
                val fetched = mutableSetOf<ItemKey>()
                for (changed in assetsAhead) keepGoing("Couldn't save the posters or subtitles of the queued downloads") { fetchAssetsAhead(fetched) }
            }
            launch {
                transfer.aheadLost.collect {
                    delay(AHEAD_RETRY_MS)
                    keepGoing("Couldn't prepare the queued downloads") { prepareNext() }
                }
            }
            while (true) keepGoing("Download queue error", pauseAfterError = true) { workOnce() }
        }
    }

    // --- Requests -------------------------------------------------------------------------------

    /** Queues a movie or an episode (a series or season id queues all its episodes). */
    override suspend fun requestItem(itemId: String): Unit = requesting {
        val s = requireSession()
        val item = api.item(itemId)
        when (item.type) {
            "Series" -> return@requesting queueSeries(s, itemId)
            "Season" -> return@requesting queueSeason(s, item.seriesId ?: throw ApiException.NotFound(), itemId)
        }
        if (!item.isDownloadable) throw NoMediaSource() // a missing episode: the row could only fail
        val o = s.owner()
        val seriesId = item.seriesId
        val plan = if (item.type == "Episode" && seriesId != null) {
            val seasonId = item.seasonId
            // A series or season the server won't show (404) gets a row made up from the episode below.
            val series = if (containers.get(o.serverId, o.userId, seriesId) == null) itemOrNull(seriesId) else null
            val season = if (seasonId != null && containers.get(o.serverId, o.userId, seasonId) == null) itemOrNull(seasonId) else null
            // The made-up rows cover a series or season row a delete removed after the check above.
            ContainerPlan(seriesId, listOfNotNull(series, season), listOfNotNull(syntheticSeries(item), seasonId?.let { syntheticSeason(item) }))
        } else {
            null
        }
        queue(s, listOf(item), seriesId, plan)
    }

    /** Queues every episode the season has now. */
    override suspend fun requestSeason(seriesId: String, seasonId: String): Unit =
        requesting { queueSeason(requireSession(), seriesId, seasonId) }

    /** Queues every episode the series has now. */
    override suspend fun requestSeries(seriesId: String): Unit = requesting { queueSeries(requireSession(), seriesId) }

    /**
     * Runs a request, which [status] shows from its start: a long series takes the server a while, and the
     * app may be left meanwhile, when it is too late to ask the system for time in the background.
     */
    private suspend fun requesting(block: suspend () -> Unit) {
        requests.update { it + 1 }
        try {
            withContext(ioContext) { block() }
        } finally {
            requests.update { it - 1 }
        }
    }

    /** For the account of [s]: what the request started as, even if the session changes meanwhile. */
    private suspend fun queueSeason(s: Session, seriesId: String, seasonId: String) {
        val series = itemOrNull(seriesId) // a series the server won't show gets a made-up row
        val episodes = api.downloadableEpisodes(seriesId, seasonId, EPISODE_FIELDS).ifEmpty { throw NothingToDownload() }
        // The seasons themselves (this one, and Specials if it lists some), not the series' season list:
        // the server hides that along with the series. One it won't show either gets a made-up row.
        val seasons = (listOf(seasonId) + episodes.mapNotNull { it.seasonId }).distinct().mapNotNull { itemOrNull(it) }
        queue(s, episodes, seriesId, containerPlan(seriesId, series, seasons, episodes))
    }

    private suspend fun queueSeries(s: Session, seriesId: String) {
        val series = itemOrNull(seriesId) // a series the server won't show gets a made-up row
        val seasons = seasonsOrEmpty(seriesId) // and so do its seasons
        val episodes = api.downloadableEpisodes(seriesId, fields = EPISODE_FIELDS).ifEmpty { throw NothingToDownload() }
        queue(s, episodes, seriesId, containerPlan(seriesId, series, seasons, episodes))
    }

    /** The server hides a series' season list along with the series (404): its seasons are then made up from the episodes. */
    private suspend fun seasonsOrEmpty(seriesId: String): List<BaseItemDto> = try {
        api.seasons(seriesId)
    } catch (_: ApiException.NotFound) {
        emptyList()
    }

    private fun requireSession(): Session = session.value ?: throw ApiException.Unauthorized()

    private suspend fun itemOrNull(id: String): BaseItemDto? = try {
        api.item(id)
    } catch (_: ApiException.NotFound) {
        null
    }

    /**
     * Series and season rows to write with a request's episodes. [fetched] ones come from the server
     * and replace what is stored; [fallback] ones are made up from an episode and only fill a gap.
     */
    private class ContainerPlan(val seriesId: String, val fetched: List<BaseItemDto>, val fallback: List<BaseItemDto>)

    /** The series, and the seasons its episodes belong to: from the server's list, or else made up from an episode. */
    private fun containerPlan(seriesId: String, series: BaseItemDto?, seasons: List<BaseItemDto>, episodes: List<BaseItemDto>): ContainerPlan {
        val byId = seasons.associateBy { it.id }
        val used = episodes.mapNotNull { it.seasonId }.distinct()
        val known = used.mapNotNull { byId[it] }
        val madeUp = used.filter { it !in byId }.map { id -> syntheticSeason(episodes.first { it.seasonId == id }) }
        val madeUpSeries = if (series == null) listOf(syntheticSeries(episodes.first(), seriesId)) else emptyList()
        return ContainerPlan(seriesId, listOfNotNull(series) + known, madeUpSeries + madeUp)
    }

    private fun syntheticSeries(episode: BaseItemDto, seriesId: String = episode.seriesId!!) =
        BaseItemDto(id = seriesId, name = episode.seriesName ?: "Unknown show", type = "Series")

    private fun syntheticSeason(episode: BaseItemDto) = BaseItemDto(
        id = episode.seasonId!!,
        name = episode.seasonName ?: episode.parentIndexNumber?.let { "Season $it" } ?: "Season",
        type = "Season",
        seriesId = episode.seriesId,
        indexNumber = episode.parentIndexNumber,
    )

    /** Call under the lock, with the episode rows, so a delete's clean-up never runs in between. */
    private suspend fun writeContainers(o: Owner, plan: ContainerPlan, now: Long) {
        suspend fun put(item: BaseItemDto, existing: OfflineContainerEntity?) {
            val isSeries = item.type == "Series"
            containers.upsert(
                OfflineContainerEntity(
                    itemId = AppDirs.safeId(item.id), serverId = o.serverId, userId = o.userId,
                    kind = if (isSeries) "Series" else "Season",
                    seriesId = if (isSeries) null else plan.seriesId,
                    title = item.name,
                    sortKey = if (isSeries) 0 else (item.indexNumber ?: 0).toLong(),
                    metadataJson = ApiJson.encodeToString(BaseItemDto.serializer(), item.copy(mediaSources = null)),
                    createdAt = existing?.createdAt ?: now,
                ),
            )
        }
        for (item in plan.fetched) put(item, containers.get(o.serverId, o.userId, item.id))
        for (item in plan.fallback) if (containers.get(o.serverId, o.userId, item.id) == null) put(item, null)
    }

    /**
     * Adds rows for [items]; done, queued and running ones are left alone, paused and failed ones re-queued,
     * except one whose delete couldn't remove its files: the user wants that gone, not downloaded again.
     */
    private suspend fun queue(s: Session, items: List<BaseItemDto>, seriesId: String?, plan: ContainerPlan?) {
        val o = s.owner()
        // Every id names a folder later: check them all first, so a bad one leaves nothing half-queued.
        val ids = items.flatMap { listOfNotNull(it.id, it.seriesId, it.seasonId) } + listOfNotNull(seriesId) +
            plan?.let { p -> listOf(p.seriesId) + (p.fetched + p.fallback).map { it.id } }.orEmpty()
        ids.forEach { AppDirs.safeId(it) }
        val now = clock()
        while (true) {
            val pendingDelete = mutex.withLock {
                // The calls above ran as whoever was signed in then: rows for an account that has gone (or
                // with another account's answers) are never written.
                if (session.value != s) throw AccountChanged()
                // A delete of one of these is still stopping its transfer, and would remove the new row
                // after it: queue once it is done instead.
                if (items.any { ItemKey(o, it.id) in deleting }) return@withLock deletesDone.value
                write(o, items, seriesId, plan, now)
                null
            } ?: break
            deletesDone.first { it != pendingDelete }
        }
        wake.trySend(Unit)
        prepareNext()
    }

    /** Call under the lock. */
    private suspend fun write(o: Owner, items: List<BaseItemDto>, seriesId: String?, plan: ContainerPlan?, now: Long) {
        plan?.let { writeContainers(o, it, now) }
        for (item in items) {
            val existing = dao.get(o.serverId, o.userId, item.id)
            when (existing?.state) {
                DownloadState.Queued, DownloadState.Downloading -> Unit
                DownloadState.Failed -> if (existing.error != CANT_DELETE) {
                    dao.updateState(o.serverId, o.userId, item.id, DownloadState.Queued, null)
                }
                DownloadState.Paused -> dao.updateState(o.serverId, o.userId, item.id, DownloadState.Queued, null)
                // A done row whose file has gone downloads again.
                DownloadState.Done -> if (!onDisk(dirs.mediaFile(o, item.id, existing.container))) dao.upsert(newRow(o, item, seriesId, now))
                null -> dao.upsert(newRow(o, item, seriesId, now))
            }
        }
    }

    private fun newRow(o: Owner, item: BaseItemDto, seriesId: String?, now: Long): DownloadEntity {
        val source = item.mediaSources?.firstOrNull()
        val isEpisode = item.type == "Episode"
        return DownloadEntity(
            itemId = item.id, serverId = o.serverId, userId = o.userId,
            kind = if (isEpisode) "Episode" else "Movie",
            // Checked now: these ids name image folders later.
            seriesId = if (isEpisode) (item.seriesId ?: seriesId)?.let(AppDirs::safeId) else null,
            seasonId = if (isEpisode) item.seasonId?.let(AppDirs::safeId) else null,
            title = item.name,
            sortKey = if (isEpisode) (item.parentIndexNumber ?: 0) * 10_000L + (item.indexNumber ?: 0) else 0L,
            metadataJson = storedJson(stored(item, source?.id, source?.mediaStreams.orEmpty())),
            mediaSourceId = source?.id,
            container = source?.container.orEmpty(),
            expectedBytes = source?.size ?: 0,
            downloadedBytes = 0,
            state = DownloadState.Queued,
            error = null,
            createdAt = now,
        )
    }

    private fun stored(item: BaseItemDto, mediaSourceId: String?, streams: List<MediaStream>) =
        StoredItem(
            item.copy(mediaSources = null), mediaSourceId,
            subtitles = streams.filter { it.isExternal && it.type == "Subtitle" },
            streams = streams.filter { it.type == "Audio" || it.type == "Subtitle" },
        )

    private fun storedJson(stored: StoredItem): String = ApiJson.encodeToString(StoredItem.serializer(), stored)

    // --- Control --------------------------------------------------------------------------------

    /** Stops the transfer and keeps the part file, so [resume] continues where it stopped. */
    override suspend fun pause(itemId: String): Unit = withContext(ioContext) {
        val o = currentOwner() ?: return@withContext
        val job = mutex.withLock {
            val row = dao.get(o.serverId, o.userId, itemId) ?: return@withContext
            if (row.state != DownloadState.Queued && row.state != DownloadState.Downloading) return@withContext
            dao.updateState(o.serverId, o.userId, itemId, DownloadState.Paused, null)
            runningJob(o, itemId)?.also { it.cancel() }
        }
        job?.join()
        prepareNext() // it may be on its way ahead of its turn, or of its job
        if (job == null) return@withContext
        // Show what is really on disk, not the last throttled progress write.
        val row = dao.get(o.serverId, o.userId, itemId) ?: return@withContext
        dao.updateProgress(o.serverId, o.userId, itemId, transfer.kept(dirs.partFile(o, itemId, row.container)))
    }

    /** Re-queues a paused or failed download. */
    override suspend fun resume(itemId: String): Unit = withContext(ioContext) {
        val o = currentOwner() ?: return@withContext
        mutex.withLock {
            val row = dao.get(o.serverId, o.userId, itemId) ?: return@withContext
            if (row.state != DownloadState.Paused && row.state != DownloadState.Failed) return@withContext
            if (row.error == CANT_DELETE) return@withContext // the user wants it gone, not downloaded again
            dao.updateState(o.serverId, o.userId, itemId, DownloadState.Queued, null)
        }
        wake.trySend(Unit)
        prepareNext()
    }

    /**
     * Cancels and removes a download: its files, then its row, and series or season rows left empty.
     * If the files can't be removed, the row stays (failed) so the delete can be tried again.
     */
    override suspend fun delete(itemId: String): Unit = withContext(ioContext) {
        deleteItem(currentOwner() ?: return@withContext, itemId)
    }

    override suspend fun deleteItems(itemIds: List<String>): Unit = withContext(ioContext) {
        deleteItems(currentOwner() ?: return@withContext, itemIds)
    }

    private suspend fun deleteItems(o: Owner, itemIds: List<String>, only: Set<DownloadState> = ANY) {
        val failures = mutableListOf<Exception>()
        heldBack(o, itemIds) {
            for (id in itemIds) {
                try {
                    deleteItem(o, id, only)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures += e
                }
            }
        }
        if (failures.isNotEmpty()) throw DownloadsNotDeleted(failures.size, itemIds.size, failures.first())
    }

    /**
     * Runs [block], which deletes [itemIds] one by one, with all of them out of the queue first: else each that
     * goes would have the next one started, only to have it deleted, or finished just before that.
     */
    private suspend fun heldBack(o: Owner, itemIds: List<String>, block: suspend () -> Unit) {
        val keys = itemIds.map { ItemKey(o, it) }
        mutex.withLock { keys.forEach { deleting[it] = (deleting[it] ?: 0) + 1 } }
        try {
            prepareNext()
            block()
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    keys.forEach(::letGo)
                    deletesDone.value++
                }
                wake.trySend(Unit)
            }
        }
    }

    /** Call under the lock. A delete of [key] is over. */
    private fun letGo(key: ItemKey) {
        val left = (deleting[key] ?: 1) - 1
        if (left > 0) deleting[key] = left else deleting.remove(key)
    }

    /** Takes a paused or failed download too: only a finished one stays. */
    override suspend fun cancel(itemId: String): Unit = withContext(ioContext) {
        deleteItem(currentOwner() ?: return@withContext, itemId, only = UNFINISHED)
    }

    /**
     * Cancels everything of the current user's that is downloading or queued; finished, paused and failed downloads stay,
     * also those that became so meanwhile. The running one goes first, before it is finished while the others are removed.
     */
    suspend fun cancelAll(): Unit = withContext(ioContext) {
        val o = currentOwner() ?: return@withContext
        val ids = dao.observeActive(o.serverId, o.userId).first().map { it.itemId }
        val runs = mutex.withLock { ids.firstOrNull { runningJob(o, it) != null } }
        deleteItems(o, ids.sortedBy { it != runs }, only = ACTIVE)
    }

    /**
     * Holds the queue, or lets it go on. Held, the running transfer stops as for a pause, but its row stays
     * in the queue and goes on from where it was: the system has taken back the time it gave the app in the
     * background, and gives it again later.
     */
    fun hold(held: Boolean) {
        this.held.value = held
    }

    private suspend fun stopWhileHeld() {
        mutex.withLock {
            if (held.value) requeueRunning()
        }
    }

    /**
     * [delete] for [o], whoever is signed in by now. A download in none of the states of [only]
     * stays. That is settled under the lock, where a download becomes finished too: once its transfer is
     * cancelled there it can't finish any more. It is still looked at again before anything is removed, as a file
     * that is here in full must never go.
     */
    private suspend fun deleteItem(o: Owner, itemId: String, only: Set<DownloadState> = ANY) {
        AppDirs.safeId(itemId)
        val key = ItemKey(o, itemId)
        val job = mutex.withLock {
            // An ordinary delete goes on without a row too: files may be left.
            if (only != ANY && dao.get(o.serverId, o.userId, itemId)?.state !in only) return
            deleting[key] = (deleting[key] ?: 0) + 1
            runningJob(o, itemId)?.also { it.cancel() }
        }
        try {
            job?.join() // the transfer has closed the part file before it goes
            prepareNext() // nor is anything still fetched for it ahead of its turn
        } finally {
            // The item is held back from the worker until this is done, so it never starts on old files.
            withContext(NonCancellable) {
                try {
                    mutex.withLock {
                        try {
                            val row = dao.get(o.serverId, o.userId, itemId)
                            if (DownloadState.Done in only || row?.state != DownloadState.Done) {
                                removeFiles(o, itemId)
                                dao.delete(o.serverId, o.userId, itemId)
                                row?.let { removeEmptyContainers(o, it.seriesId, it.seasonId) }
                            }
                        } finally {
                            letGo(key)
                            deletesDone.value++
                        }
                    }
                } finally {
                    wake.trySend(Unit)
                }
            }
        }
    }

    /**
     * Call under the lock. If the download's own folder can't go, the row is marked so the user sees why
     * and can delete again. Its poster goes as far as it can: one held open (an image viewer on Windows)
     * must not keep a download whose media is already gone.
     */
    private suspend fun removeFiles(o: Owner, itemId: String) {
        try {
            deleteTree(dirs.downloadDir(o, itemId))
        } catch (e: Exception) {
            if (dao.get(o.serverId, o.userId, itemId) != null) {
                dao.updateState(o.serverId, o.userId, itemId, DownloadState.Failed, CANT_DELETE)
            }
            throw e
        }
        removePoster(o, itemId)
    }

    /** Best effort: a poster left behind is only logged. */
    private fun removePoster(o: Owner, itemId: String) {
        try {
            dirs.imageFile(o, itemId).parent?.let(::deleteTree)
        } catch (e: Exception) {
            println("Couldn't remove the poster of $itemId: $e")
        }
    }

    /** Deletes every episode of a series and its offline series and season rows. */
    override suspend fun deleteSeries(seriesId: String): Unit = withContext(ioContext) {
        val o = currentOwner() ?: return@withContext
        if (seriesId.isBlank()) return@withContext
        // One episode whose files can't go (open in a player) must not keep the others on disk.
        val failures = mutableListOf<Exception>()
        val rows = dao.forSeries(o.serverId, o.userId, seriesId)
        heldBack(o, rows.map { it.itemId }) {
            for (row in rows) {
                try {
                    deleteItem(o, row.itemId) // the account that asked, even if another signs in meanwhile
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures += e
                }
            }
        }
        mutex.withLock {
            if (dao.forSeries(o.serverId, o.userId, seriesId).isEmpty()) {
                removeContainers(o, containers.forSeries(o.serverId, o.userId, seriesId).map { it.itemId })
            }
        }
        if (failures.isNotEmpty()) throw DeleteFailed(failures)
    }

    /** Call under the lock. */
    private suspend fun removeEmptyContainers(o: Owner, seriesId: String?, seasonId: String?) {
        val empty = buildList {
            if (seasonId != null && dao.forSeason(o.serverId, o.userId, seasonId).isEmpty()) add(seasonId)
            if (seriesId != null && dao.forSeries(o.serverId, o.userId, seriesId).isEmpty()) {
                containers.forSeries(o.serverId, o.userId, seriesId).forEach { add(it.itemId) }
            }
        }
        removeContainers(o, empty.distinct())
    }

    /**
     * Call under the lock. Every row goes first; the posters after, as far as they can: one held open
     * (a viewer on Windows) must not keep the rows, or fail a delete whose download is already gone.
     */
    private suspend fun removeContainers(o: Owner, itemIds: List<String>) {
        for (id in itemIds) containers.delete(o.serverId, o.userId, id)
        for (id in itemIds) removePoster(o, id)
    }

    // --- Lookup ---------------------------------------------------------------------------------

    /** The episodes of [seriesId] with a finished file on this device, as they were saved. */
    suspend fun downloadedEpisodes(seriesId: String): List<BaseItemDto> = withContext(ioContext) {
        val o = currentOwner() ?: return@withContext emptyList()
        dao.forSeries(o.serverId, o.userId, seriesId)
            .filter { it.kind == "Episode" && it.state == DownloadState.Done && onDisk(dirs.mediaFile(o, it.itemId, it.container)) }
            .mapNotNull { row ->
                try {
                    ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson).item
                } catch (e: Exception) {
                    null
                }
            }
    }

    /** The finished file for [itemId], or null. A done row whose file has gone becomes failed. */
    suspend fun localMedia(itemId: String): LocalMedia? = withContext(ioContext) {
        val o = currentOwner() ?: return@withContext null
        val row = dao.get(o.serverId, o.userId, itemId) ?: return@withContext null
        if (row.state != DownloadState.Done) return@withContext null
        val media = dirs.mediaFile(o, itemId, row.container)
        if (!onDisk(media)) {
            mutex.withLock {
                if (dao.get(o.serverId, o.userId, itemId)?.state == DownloadState.Done) {
                    dao.updateState(o.serverId, o.userId, itemId, DownloadState.Failed, MISSING_FILE)
                }
            }
            return@withContext null
        }
        val stored = try {
            ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson)
        } catch (e: Exception) {
            StoredItem(BaseItemDto(id = itemId, name = row.title, type = row.kind), row.mediaSourceId, emptyList())
        }
        val subtitles = stored.subtitles.mapNotNull { sub ->
            val candidates = (listOf(ApiUrls.subtitleFormat(sub.codec)) + DownloadAssets.SUBTITLE_EXTENSIONS).distinct()
            candidates.map { dirs.subtitleFile(o, itemId, sub.index, it) }.firstOrNull(::onDisk)
                ?.let { ExternalSubtitle(sub.index, it.toString(), sub.language, sub.title) }
        }
        LocalMedia(media.toString(), stored.item, subtitles, stored.streams, stored.segments)
    }

    /**
     * Asks the server for the segments of a download that is played, and saves them with it: an older download has none, and the server
     * may have found more since. Fails when the server can't be asked; what was saved stays then.
     */
    suspend fun refreshSegments(itemId: String): List<MediaSegmentDto> = withContext(ioContext) {
        val o = currentOwner() ?: throw ApiException.Unauthorized()
        val sourceId = dao.get(o.serverId, o.userId, itemId)?.mediaSourceId ?: itemId
        val segments = api.mediaSegments(sourceId)
        try {
            saveSegments(o, itemId, sourceId, segments)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("Couldn't save the segments of $itemId: ${e.message}") // they are there for this playback
        }
        segments
    }

    /** Into the row as it is now, unless it is gone or of another file, or has them already. */
    private suspend fun saveSegments(o: Owner, itemId: String, sourceId: String, segments: List<MediaSegmentDto>) = mutex.withLock {
        val row = dao.get(o.serverId, o.userId, itemId)?.takeIf { (it.mediaSourceId ?: itemId) == sourceId } ?: return@withLock
        val stored = storedIn(row) ?: return@withLock
        if (stored.segments != segments) dao.updateMetadata(o.serverId, o.userId, itemId, storedJson(stored.copy(segments = segments)))
    }

    private fun storedIn(row: DownloadEntity): StoredItem? = try {
        ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson)
    } catch (_: Exception) {
        null
    }

    /** The segments of a source that is being downloaded; null when the server doesn't say, which is no reason to fail. */
    private suspend fun segmentsOf(sourceId: String): List<MediaSegmentDto>? = try {
        withTimeoutOrNull(SEGMENTS_WAIT_MS) { api.mediaSegments(sourceId) }
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive() // really stopped: pass it on
        null
    } catch (_: Exception) {
        null
    }

    // --- Worker ---------------------------------------------------------------------------------

    /** A done row whose file is gone (removed by hand, a cleaned disk) no longer counts as downloaded. */
    private suspend fun markMissingFiles() {
        for (row in dao.allDone()) {
            val owner = Owner(row.serverId, row.userId)
            if (!onDisk(dirs.mediaFile(owner, row.itemId, row.container))) {
                dao.updateState(row.serverId, row.userId, row.itemId, DownloadState.Failed, MISSING_FILE)
            }
        }
    }

    /** Runs the next queued download of the current user to its end, or waits for work. */
    private suspend fun workOnce() {
        held.first { !it }
        keepGoing("Couldn't prepare the queued downloads") { prepareNext() }
        val s = session.value
        val o = s?.owner()
        val next = o?.let { nextComplete(it) ?: dao.nextQueued(it.serverId, it.userId) }
        if (s == null || o == null || next == null) {
            wake.receive()
            return
        }
        var deletePending = false
        val job = mutex.withLock {
            if (session.value != s || held.value) return@withLock null
            if (ItemKey(o, next.itemId) in deleting) {
                deletePending = true // its old files are still being removed; the delete wakes the worker
                return@withLock null
            }
            val row = dao.get(o.serverId, o.userId, next.itemId)?.takeIf { it.state == DownloadState.Queued } ?: return@withLock null
            dao.updateState(o.serverId, o.userId, row.itemId, DownloadState.Downloading, null)
            scope.launch(ioContext, CoroutineStart.LAZY) {
                try {
                    download(s, o, row.itemId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Ends normally, so the check below marks the row failed instead of leaving it spinning.
                    println("Download of ${row.itemId} stopped: $e")
                }
            }.also { running = Running(o, row.itemId, it) }
        }
        if (job == null) {
            if (deletePending) wake.receive()
            return
        }
        job.start()
        keepGoing("Couldn't prepare the queued downloads") { prepareNext() } // one place further on
        job.join()
        mutex.withLock {
            if (running?.job === job) running = null
            // Every path ends in a state; a row still downloading here is a bug, never left spinning.
            val left = dao.get(o.serverId, o.userId, next.itemId)
            if (!job.isCancelled && left?.state == DownloadState.Downloading) {
                fail(left, "Download stopped unexpectedly")
            }
        }
    }

    /** The first queued download whose file is here in full already, from a transfer that runs ahead: it goes before the others. */
    private suspend fun nextComplete(o: Owner, except: String? = null): DownloadEntity? {
        if (!transfer.runsAhead) return null
        return dao.queued(o.serverId, o.userId, PREPARED + 1).firstOrNull {
            it.itemId != except && ItemKey(o, it.itemId) !in deleting && transfer.complete(dirs.partFile(o, it.itemId, it.container))
        }
    }

    /** Runs [block]; an error is logged instead of ending the queue for the rest of the run. */
    private suspend fun keepGoing(what: String, pauseAfterError: Boolean = false, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("$what: $e")
            if (pauseAfterError) delay(ERROR_PAUSE_MS) // don't spin on a database that keeps failing
        }
    }

    /** A sign-out or another user: stop the transfer and put it back in its owner's queue. */
    private suspend fun onSessionChanged() {
        mutex.withLock { requeueRunning() }
        wake.trySend(Unit)
        prepareNext()
    }

    /** Call under the lock. Stops the running transfer and puts its row back in the queue. */
    private suspend fun requeueRunning() {
        val r = running ?: return
        val row = dao.get(r.owner.serverId, r.owner.userId, r.itemId)
        if (row?.state == DownloadState.Downloading || row?.state == DownloadState.Queued) {
            dao.updateState(r.owner.serverId, r.owner.userId, r.itemId, DownloadState.Queued, null)
        }
        r.job.cancel()
    }

    /** Call under the lock. */
    private suspend fun fail(row: DownloadEntity, error: String) {
        dao.updateState(row.serverId, row.userId, row.itemId, DownloadState.Failed, error)
        onEnded(downloadEnded(row, error))
    }

    /**
     * Tells a transfer that can fetch files ahead of their turn which ones come next, as they are now, and so
     * also which don't any more. As the system fetches them without the app, only as many as there is room for.
     */
    private suspend fun prepareNext() {
        if (!transfer.runsAhead) return
        preparing.withLock {
            var turn: Path? = null
            val next = mutex.withLock {
                val s = session.value ?: return@withLock emptyList()
                val o = s.owner()
                var room = freeBytes(dirs.root) - FREE_SPACE_MARGIN
                suspend fun toFetch(row: DownloadEntity) =
                    (row.expectedBytes - transfer.kept(dirs.partFile(Owner(row.serverId, row.userId), row.itemId, row.container))).coerceAtLeast(0)
                running?.takeIf { it.job.isActive }?.let { r ->
                    dao.get(r.owner.serverId, r.owner.userId, r.itemId)?.let {
                        turn = dirs.partFile(r.owner, r.itemId, it.container)
                        room -= toFetch(it)
                    }
                }
                dao.queued(o.serverId, o.userId, PREPARED)
                    .filter { ItemKey(o, it.itemId) !in deleting && runningJob(o, it.itemId) == null }
                    .takeWhile { row ->
                        room -= toFetch(row)
                        room >= 0
                    }
                    .map { NextFile(ApiUrls.stream(s.serverUrl, it.itemId, it.mediaSourceId ?: it.itemId), streamHeaders(s), dirs.partFile(o, it.itemId, it.container)) }
            }
            transfer.prepare(next, turn)
            assetsAhead.trySend(Unit)
        }
    }

    /**
     * Saves the posters and subtitles of the running file and those that come next while the server is there: a file
     * the system fetches may be finished when it isn't any more, and nothing asks for them later. [fetched] are those done in this run of the app.
     */
    private suspend fun fetchAssetsAhead(fetched: MutableSet<ItemKey>) {
        val s = session.value ?: return
        val o = s.owner()
        val turn = mutex.withLock { running?.takeIf { it.owner == o && it.job.isActive }?.itemId }?.let { dao.get(o.serverId, o.userId, it) }
        for (row in listOfNotNull(turn) + dao.queued(o.serverId, o.userId, PREPARED)) {
            val key = ItemKey(o, row.itemId)
            suspend fun wanted() = key !in deleting && dao.get(o.serverId, o.userId, row.itemId) != null
            if (key in fetched || session.value != s || !mutex.withLock { wanted() }) continue
            val stored = try {
                ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson)
            } catch (_: Exception) {
                continue
            }
            fetchingAssets.withLock { assets.fetch(s, stored, row.seriesId) }
            val sourceId = row.mediaSourceId ?: row.itemId
            segmentsOf(sourceId)?.let { saveSegments(o, row.itemId, sourceId, it) }
            mutex.withLock {
                // Deleted meanwhile: what was saved after that goes too. In a batch the item is still held back then,
                // though its own delete is over; one that still has its row is yet to be deleted, files and all.
                if (wanted()) fetched += key else if (dao.get(o.serverId, o.userId, row.itemId) == null) removeFiles(o, row.itemId)
            }
        }
    }

    private fun streamHeaders(s: Session) = mapOf(HttpHeaders.Authorization to authorizationHeader(clientInfo, s.token))

    private fun runningJob(o: Owner, itemId: String): Job? = running?.takeIf { it.owner == o && it.itemId == itemId }?.job

    private suspend fun download(s: Session, o: Owner, itemId: String) {
        try {
            downloadWithRetries(s, o, itemId)
        } catch (_: SessionChanged) {
            // finish() put the row back in its owner's queue
        } catch (_: RowDeleted) {
            // a delete removed it meanwhile: nothing to record
        }
    }

    private suspend fun downloadWithRetries(s: Session, o: Owner, itemId: String) {
        var attempt = 0
        while (true) {
            var progressed = false
            val e: Exception = try {
                downloadOnce(s, o, itemId) {
                    if (!progressed) onProgressed()
                    progressed = true
                }
                return
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive() // really stopped (pause, delete, sign-out): pass it on
                // A call the engine gave up on while the download is still wanted: retried like a network error,
                // never left as a cancelled job with its row still downloading.
                ApiException.Network(e)
            } catch (e: SessionChanged) {
                throw e // finish() put the row back in its owner's queue: nothing to retry or record
            } catch (e: RowDeleted) {
                throw e
            } catch (e: Exception) {
                e
            }
            if (e is ApiException.Unauthorized || e is TransferException.Unauthorized) {
                // Keep the row for after the next sign-in, sign out, and wait for that so the queue doesn't spin on 401s.
                finish(s, itemId) { dao.updateState(o.serverId, o.userId, itemId, DownloadState.Queued, null) }
                if (e is TransferException.Unauthorized) onUnauthorized(s.token)
                session.first { it != s }
                return
            }
            if (progressed) attempt = 0 // a flaky connection that still moves forward keeps going
            if (isRetryable(e) && attempt < retryDelaysMs.size) {
                delay(retryDelaysMs[attempt++])
                continue
            }
            if (isRetryable(e) && nextComplete(o, except = itemId) != null) {
                // Files behind it are here in full, and can be finished and played meanwhile.
                finish(s, itemId) { dao.updateState(o.serverId, o.userId, itemId, DownloadState.Queued, null) }
                return
            }
            if (isRetryable(e)) {
                // The whole server may be gone: hold the queue until it is back, instead of failing every item in turn.
                finish(s, itemId) { dao.updateState(o.serverId, o.userId, itemId, DownloadState.Queued, WAITING_FOR_SERVER) }
                if (waitForServer()) {
                    finish(s, itemId) { dao.updateState(o.serverId, o.userId, itemId, DownloadState.Downloading, null) }
                    attempt = 0
                    continue
                }
            }
            if (e is TransferException.SizeMismatch) deletePart(o, itemId)
            println("Download of $itemId failed: $e")
            finish(s, itemId) { dao.get(o.serverId, o.userId, itemId)?.let { fail(it, messageFor(e)) } }
            return
        }
    }

    /** What there is to download of an item, by the server's word. */
    private data class Asked(val stored: StoredItem, val sourceId: String, val container: String, val expectedBytes: Long?)

    /** The server's word from when the item was queued, if its file is here in full; else null. */
    private suspend fun askedBefore(o: Owner, itemId: String): Asked? {
        val row = dao.get(o.serverId, o.userId, itemId)?.takeIf { transfer.complete(dirs.partFile(o, itemId, it.container)) } ?: return null
        val stored = try {
            ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson)
        } catch (_: Exception) {
            return null
        }
        return Asked(stored, row.mediaSourceId ?: itemId, row.container, row.expectedBytes.takeIf { it > 0 })
    }

    private suspend fun downloadOnce(s: Session, o: Owner, itemId: String, onBytes: () -> Unit) {
        var offline = false
        val asked = try {
            // What is here in full only asks for news of the item, and doesn't wait for a server that is out of reach.
            val item = if (askedBefore(o, itemId) == null) api.item(itemId) else {
                withTimeoutOrNull(COMPLETE_ASK_MS) { api.item(itemId) } ?: throw ApiException.Network(IOException("The server didn't answer in time"))
            }
            val source = item.mediaSources?.firstOrNull() ?: throw NoMediaSource()
            val container = source.container ?: dao.get(o.serverId, o.userId, itemId)?.container.orEmpty()
            Asked(stored(item, source.id, source.mediaStreams), source.id, container, source.size?.takeIf { it > 0 })
        } catch (e: ApiException) {
            // The system may have fetched the whole file while the app was away, and the server be out of reach by now: it is
            // finished as it was queued, and can be played.
            if (!isRetryable(e)) throw e
            offline = true
            askedBefore(o, itemId) ?: throw e
        }
        val (stored, sourceId, container, expected) = asked
        val item = stored.item
        val segments = if (offline) null else segmentsOf(sourceId)
        val part = dirs.partFile(o, itemId, container)
        var resumeSize: Long? = null
        finish(s, itemId) {
            val row = dao.get(o.serverId, o.userId, itemId) ?: throw RowDeleted()
            // Another container is another file name: the old part is of a file that has changed. Compared as
            // file names, not strings: "MKV,webm" and "mkv" name the same part.
            val oldPart = dirs.partFile(o, itemId, row.container)
            if (oldPart.toString() != part.toString()) deletePart(oldPart)
            // A part is checked against the size the stream gave when it started (saved below), not the
            // metadata, which can be stale; a changed file then starts over in the transfer.
            if (transfer.kept(part) > 0 && row.expectedBytes > 0) resumeSize = row.expectedBytes
            // Without an answer, what was found while it waited in the queue, if that is of the same file.
            val found = segments ?: row.takeIf { it.mediaSourceId == sourceId }?.let(::storedIn)?.segments.orEmpty()
            dao.upsert(
                row.copy(
                    title = item.name, metadataJson = storedJson(stored.copy(segments = found)), mediaSourceId = sourceId, container = container,
                    expectedBytes = resumeSize ?: expected ?: 0, downloadedBytes = transfer.kept(part),
                ),
            )
        }
        val size = resumeSize ?: expected
        val existing = transfer.kept(part)
        // Before asking, a resume is assumed; onTotal checks again once the stream says what it sends.
        val left = (size ?: 0) - existing
        // A complete part (streamed in full, only waiting for its rename) needs no room, margin included.
        if ((size == null || left > 0) && freeBytes(dirs.root) < left + FREE_SPACE_MARGIN) throw NotEnoughSpace()

        var lastWrite = clock()
        val total = transfer.run(
            ApiUrls.stream(s.serverUrl, itemId, sourceId),
            streamHeaders(s),
            part,
            size,
            onTotal = { total, kept ->
                // The stream's own size, before a byte is written: the check above went by metadata, which
                // can be stale or say nothing. Only the part's bytes the transfer keeps count as done: none when
                // the server ignored the range and sends the file whole. The rest of the part is still on disk
                // but is about to be rewritten from its start, so its room counts as free. (At the end of a body
                // without a length nothing is left to check.)
                val left = total - kept
                val rewritten = (sizeOf(part) - kept).coerceAtLeast(0)
                if (left > 0 && freeBytes(dirs.root) + rewritten < left + FREE_SPACE_MARGIN) throw NotEnoughSpace()
                finish(s, itemId) { dao.get(o.serverId, o.userId, itemId)?.let { dao.upsert(it.copy(expectedBytes = total)) } }
            },
        ) { bytes ->
            onBytes()
            val now = clock()
            if (now - lastWrite >= progressIntervalMs) {
                lastWrite = now
                // A body without a length (or a disk something else fills) stops well before the disk is full;
                // one that passed the checks above never gets this low.
                if (freeBytes(dirs.root) < FREE_SPACE_MARGIN / 2) throw NotEnoughSpace()
                dao.updateProgress(o.serverId, o.userId, itemId, bytes)
            }
        }
        try {
            suspend fun fetchAssets() = fetchingAssets.withLock { assets.fetch(s, stored, item.seriesId) }
            if (offline) withTimeoutOrNull(OFFLINE_ASSETS_MS) { fetchAssets() } else fetchAssets()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive() // really stopped: pass it on; a dropped call is like any failure here
            println("Couldn't save the posters or subtitles of $itemId: ${e.message}")
        } catch (e: Exception) {
            println("Couldn't save the posters or subtitles of $itemId: ${e.message}") // the video still plays
        }
        finish(s, itemId) {
            // The media file appears only now, together with Done: a partial file is never playable.
            val media = dirs.mediaFile(o, itemId, container)
            try {
                fs.delete(media, mustExist = false)
                fs.atomicMove(part, media)
            } catch (e: IOException) {
                throw TransferException.DiskWrite(e)
            }
            val row = dao.get(o.serverId, o.userId, itemId) ?: return@finish
            dao.upsert(row.copy(state = DownloadState.Done, error = null, downloadedBytes = total, expectedBytes = total))
            onEnded(downloadEnded(row, error = null))
        }
    }

    /**
     * Runs [block] under the lock unless the transfer was stopped meanwhile, so a pause, delete or
     * sign-out is never overwritten by a late state change. If [s] is no longer the session (signed
     * out, another user) the row goes back to its owner's queue instead, and [SessionChanged] ends
     * the download, whatever it was about to record.
     */
    private suspend fun finish(s: Session, itemId: String, block: suspend () -> Unit) {
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            if (session.value != s) {
                val o = s.owner()
                val state = dao.get(o.serverId, o.userId, itemId)?.state
                if (state == DownloadState.Downloading || state == DownloadState.Queued) {
                    dao.updateState(o.serverId, o.userId, itemId, DownloadState.Queued, null)
                }
                throw SessionChanged()
            }
            block()
        }
    }

    private fun isRetryable(e: Exception): Boolean = when (e) {
        is ApiException.Network, is TransferException.Network -> true
        is ApiException.Http -> e.status in RETRYABLE_STATUS
        is TransferException.Http -> e.status in RETRYABLE_STATUS
        else -> false
    }

    private fun messageFor(e: Exception): String = when (e) {
        is ApiException.Network, is TransferException.Network -> "Network error"
        is ApiException.NotFound, is TransferException.NotFound -> "Removed from the server"
        is TransferException.DiskWrite, is IOException -> "Couldn't write the file. Is the disk full?"
        is TransferException.SizeMismatch -> "The file on the server changed. Retry to download it again."
        is TransferException.Http -> "The server answered ${e.status}"
        is ApiException -> e.message ?: "The server refused the download"
        is NotEnoughSpace -> "Not enough space"
        is NoMediaSource -> "This item has no file to download"
        else -> e.message ?: "Download failed"
    }

    private fun deletePart(o: Owner, itemId: String) {
        val dir = dirs.downloadDir(o, itemId)
        if (!fs.exists(dir)) return
        fs.list(dir).filter { ".part" in it.name }.forEach { fs.delete(it, mustExist = false) }
    }

    /** Deletes [part] and what a transfer keeps beside it under its name. */
    private fun deletePart(part: Path) {
        val dir = part.parent?.takeIf(fs::exists) ?: return
        fs.list(dir).filter { it.name.startsWith(part.name) }.forEach { fs.delete(it, mustExist = false) }
    }

    private fun currentOwner(): Owner? = session.value?.owner()

    private fun sizeOf(path: Path): Long = fs.metadataOrNull(path)?.takeIf { it.isRegularFile }?.size ?: 0L

    private fun onDisk(path: Path): Boolean = fs.metadataOrNull(path)?.isRegularFile == true

    private fun deleteTree(path: Path) {
        val meta = fs.metadataOrNull(path) ?: return
        if (meta.isDirectory) fs.list(path).forEach(::deleteTree)
        fs.delete(path, mustExist = false)
    }

    private class NotEnoughSpace : Exception("Not enough space")
    private class SessionChanged : Exception("Signed out, or another user signed in")
    private class RowDeleted : Exception("Deleted while it was downloading")
    private class AccountChanged : Exception("The account changed before the download could start")
    private class DeleteFailed(failures: List<Exception>) :
        Exception("Couldn't delete ${failures.size} of the episodes: ${failures.first().message}", failures.first())
    private class NoMediaSource : Exception("This item has no file to download")
    private class NothingToDownload : Exception("There is nothing to download here")

    companion object {
        const val FREE_SPACE_MARGIN = 500L * 1024 * 1024
        /** What a queued episode keeps: its file details, and its overview for browsing offline. */
        private val EPISODE_FIELDS = listOf("Overview", "MediaSources")
        /** How many queued files a transfer that runs ahead is given: the system runs them without the app, in order. */
        private const val PREPARED = 10
        /** Not at once, as what made one fail (no server) makes the next one fail too. */
        private const val AHEAD_RETRY_MS = 10_000L
        /** For the posters of a file that is finished without the server, in case it does answer. */
        private const val OFFLINE_ASSETS_MS = 5_000L
        private const val SEGMENTS_WAIT_MS = 5_000L
        private const val COMPLETE_ASK_MS = 3_000L
        private const val END_MS = 1_000L
        private val ANY = DownloadState.entries.toSet()
        private val UNFINISHED = ANY - DownloadState.Done
        private val ACTIVE = setOf(DownloadState.Queued, DownloadState.Downloading)
        private const val ERROR_PAUSE_MS = 5_000L
        private const val MISSING_FILE = "File is missing"
        const val WAITING_FOR_SERVER = "Waiting for the server"
        /** The error of a row whose delete couldn't remove its files: the way on is to delete again, never to download. */
        const val CANT_DELETE = "Couldn't delete the files. Close what uses them and try again."
        private val RETRYABLE_STATUS = setOf(502, 503, 504)
    }
}

private fun Session.owner() = Owner(serverId, userId)

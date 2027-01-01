package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.playback.ARTWORK_MAX_BYTES
import dev.jellyfinrust.client.playback.Artwork
import dev.jellyfinrust.client.playback.NoMediaControls
import dev.jellyfinrust.client.playback.RemotePlayback
import dev.jellyfinrust.client.playback.artworkUrl
import dev.jellyfinrust.client.playback.fromSocket
import dev.jellyfinrust.client.playback.mediaSegments
import dev.jellyfinrust.client.playback.playstateCommand
import dev.jellyfinrust.client.playback.PlaybackNegotiation
import dev.jellyfinrust.client.playback.PlaybackReporter
import dev.jellyfinrust.client.playback.buildDeviceProfile
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlaybackSourceResolver
import dev.jellyfinrust.client.ui.navigation.Route
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import kotlin.time.Clock

/** The player screen's model, wired to the app's repositories, the platform's player and its window. */
fun playerModel(graph: AppGraph, itemId: String, restart: Boolean = false, bitrateWaitMs: Long = BITRATE_WAIT_MS, from: RemotePlayback? = null, sleepClock: () -> Long = { Clock.System.now().toEpochMilliseconds() }, openingMs: Long = PlayerModel.OPENING_MS): PlayerModel {
    val session = { graph.sessionRepository.session.value }
    graph.takenOver.dismiss() // the user has gone on to something else
    val reporter = PlaybackReporter(
        graph.api, graph.database.playbackPositionDao(), graph.connectivity, session,
        clock = { Clock.System.now().toEpochMilliseconds() },
        queue = graph.playbackReports, // pending work, so quitting right after closing the player still sends the stop report
        changes = graph.watchStateChanges,
    )
    return PlayerModel(
        itemId = itemId,
        resolver = PlaybackSourceResolver(
            graph.libraryRepository, session,
            local = graph.downloadManager::localMedia,
            localPosition = { id -> session()?.let { graph.database.playbackPositionDao().get(it.serverId, it.userId, id) } },
            // The stored copy now; a fresh one is fetched meanwhile, for the next start (a setting may have changed in the web).
            subtitlePrefs = { graph.subtitlePrefs.stored(session()?.let { it.serverId to it.userId }).also { graph.subtitlePrefs.refresh() } },
            negotiation = PlaybackNegotiation(
                playbackInfo = { id, request -> graph.api.playbackInfo(id, request) },
                // Measured once in a while; a play never waits long for it, and a slow test only leaves the limit it assumes.
                bitrateLimit = {
                    val owner = session()?.let { it.serverId + it.userId }.orEmpty()
                    graph.streamingBitrate.limitWithin(owner, bitrateWaitMs)
                },
                profile = { limit -> buildDeviceProfile(graph.platform.deviceCapabilities(), graph.platform.deviceName, limit) },
                maxVideoSize = { graph.platform.deviceCapabilities().video.firstOrNull { it.codec == "h264" }?.let { it.transcodeWidth to it.transcodeHeight } },
            ),
            failedToDecode = graph.decodeFailures,
        ),
        createPlayer = graph.platform::createVideoPlayer,
        reporter = reporter,
        window = graph.platform.windowController,
        cleanup = graph.pendingScope, // libmpv is shut down properly even when the app quits during playback
        beforeResolve = graph::awaitPlaybackReports, // Play right after closing resumes from the new position
        episodes = SeriesEpisodes(
            fromServer = { seriesId -> graph.connectivity.guard { graph.api.episodes(seriesId, fields = emptyList()) } },
            downloaded = graph.downloadManager::downloadedEpisodes,
        )::invoke,
        // Which episodes can be played changes with the connection, also while one plays.
        offline = offlineFlag(graph.connectivity.state),
        sleepClock = sleepClock,
        sleepMinuteMs = graph.platform.sleepMinuteMs,
        afterStop = graph::awaitPlaybackReports, // bounded: the stop report is on its way before the app quits
        exitApp = {
            val exited = graph.platform.exitApp()
            // Back to the root, disposing every screen: the warm app a relaunch finds starts as a cold start does.
            graph.navigator.resetTo(if (session() == null) Route.Login else Route.Home)
            exited
        },
        onScreen = { graph.platform.onScreen },
        openingMs = openingMs,
        restart = restart,
        mediaControls = graph.platform.mediaControls,
        // Only where there are media controls to show it in: the desktop asks for no picture.
        artwork = { item ->
            if (graph.platform.mediaControls === NoMediaControls) null
            else session()?.let { artworkUrl(it.serverUrl, item) }?.let { loadArtwork(graph.imageHttp, it) }
        },
        // The player is the top screen whenever it plays.
        leave = { if (graph.navigator.current.route is Route.Player) graph.navigator.pop() },
        afterEpisode = { graph.settings.afterEpisode.value.value },
        segments = { playback ->
            mediaSegments(
                if (playback.source is PlaybackSource.Local) graph.downloadManager.refreshSegments(playback.item.id)
                else graph.api.mediaSegments(playback.mediaSourceId ?: playback.item.id),
            )
        },
        segmentAction = { kind -> graph.settings.segmentAction(kind).value.value },
        takeOver = from?.let { { graph.playbackTransfer.takeOver(it) } },
        onTakenOver = graph.takenOver::show,
        commands = fromSocket { onOpen, onCommand ->
            graph.connectivity.state.first { it != ConnectionState.Offline } // a download plays on without the server
            // The start goes first: a stop meant for the playback before this one is then no longer sent.
            if (!reporter.awaitStart()) return@fromSocket
            graph.api.listen(onOpen) { message -> playstateCommand(message)?.let { onCommand(it) } }
        },
    )
}

/** The picture at [url] for the media controls; null when it can't be had in [timeoutMs] or is larger than [ARTWORK_MAX_BYTES]. */
internal suspend fun loadArtwork(http: HttpClient, url: String, timeoutMs: Long = ARTWORK_TIMEOUT_MS): Artwork? = try {
    withTimeoutOrNull(timeoutMs) {
        http.prepareGet(url).execute { response ->
            val length = response.contentLength()
            if (!response.status.isSuccess() || (length != null && length > ARTWORK_MAX_BYTES)) return@execute null
            // One byte more than allowed is read at most: a picture without a length is not taken whole to be measured.
            val bytes = response.bodyAsChannel().readBuffer(ARTWORK_MAX_BYTES + 1L).readByteArray()
            if (bytes.size > ARTWORK_MAX_BYTES) null else Artwork(bytes)
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private const val ARTWORK_TIMEOUT_MS = 10_000L

/** The longest a play waits for the bandwidth measurement. */
private const val BITRATE_WAIT_MS = 6_000L

/**
 * Waits, at most [AppGraph.REPORTS_WAIT_MS] (by the graph's [AppGraph.timeouts]), for playback reports still on their way to the server,
 * so a screen shown after the player reads the new position. Other pending work (a player shutting
 * down) isn't waited for.
 */
suspend fun AppGraph.awaitPlaybackReports() {
    withTimeoutOrNull(timeouts.reportsWaitMs) { playbackReports.flush() }
}

package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.playback.PlaybackNegotiation
import dev.jellyfinrust.client.playback.PlaybackReporter
import dev.jellyfinrust.client.playback.StreamingBitrate
import dev.jellyfinrust.client.playback.buildDeviceProfile
import dev.jellyfinrust.client.playback.PlaybackSourceResolver
import dev.jellyfinrust.client.ui.navigation.Route
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock

/** The player screen's model, wired to the app's repositories, the platform's player and its window. */
fun playerModel(graph: AppGraph, itemId: String, restart: Boolean = false): PlayerModel {
    val session = { graph.sessionRepository.session.value }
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
                    withTimeoutOrNull(BITRATE_WAIT_MS) { graph.streamingBitrate.limit(owner) } ?: StreamingBitrate.DEFAULT_BITRATE
                },
                profile = { limit -> buildDeviceProfile(graph.platform.deviceCapabilities(), graph.platform.deviceName, limit) },
                maxVideoSize = { graph.platform.deviceCapabilities().video.firstOrNull { it.codec == "h264" }?.let { it.maxWidth to it.maxHeight } },
            ),
            failedToDecode = graph.decodeFailures,
        ),
        createPlayer = graph.platform::createVideoPlayer,
        reporter = PlaybackReporter(
            graph.api, graph.database.playbackPositionDao(), graph.connectivity, session,
            clock = { Clock.System.now().toEpochMilliseconds() },
            queue = graph.playbackReports, // pending work, so quitting right after closing the player still sends the stop report
            changes = graph.watchStateChanges,
        ),
        window = graph.platform.windowController,
        cleanup = graph.pendingScope, // libmpv is shut down properly even when the app quits during playback
        beforeResolve = graph::awaitPlaybackReports, // Play right after closing resumes from the new position
        episodes = SeriesEpisodes(
            fromServer = { seriesId -> graph.connectivity.guard { graph.api.episodes(seriesId, fields = emptyList()) } },
            downloaded = graph.downloadManager::downloadedEpisodes,
        )::invoke,
        // Which episodes can be played changes with the connection, also while one plays.
        offline = offlineFlag(graph.connectivity.state),
        sleepMinuteMs = graph.platform.sleepMinuteMs,
        afterStop = graph::awaitPlaybackReports, // bounded: the stop report is on its way before the app quits
        exitApp = {
            val exited = graph.platform.exitApp()
            // Back to the root, disposing every screen: the warm app a relaunch finds starts as a cold start does.
            graph.navigator.resetTo(if (session() == null) Route.Login else Route.Home)
            exited
        },
        restart = restart,
    )
}

/** The longest a play waits for the bandwidth measurement. */
private const val BITRATE_WAIT_MS = 6_000L

/**
 * Waits, at most [AppGraph.REPORTS_WAIT_MS], for playback reports still on their way to the server,
 * so a screen shown after the player reads the new position. Other pending work (a player shutting
 * down) isn't waited for.
 */
suspend fun AppGraph.awaitPlaybackReports() {
    withTimeoutOrNull(AppGraph.REPORTS_WAIT_MS) { playbackReports.flush() }
}

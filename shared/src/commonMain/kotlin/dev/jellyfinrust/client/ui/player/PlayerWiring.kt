package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.playback.PlaybackReporter
import dev.jellyfinrust.client.playback.PlaybackSourceResolver
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock

/** The player screen's model, wired to the app's repositories, the platform's player and its window. */
fun playerModel(graph: AppGraph, itemId: String): PlayerModel {
    val session = { graph.sessionRepository.session.value }
    return PlayerModel(
        itemId = itemId,
        resolver = PlaybackSourceResolver(
            graph.libraryRepository, session,
            local = graph.downloadManager::localMedia,
            localPosition = { id -> session()?.let { graph.database.playbackPositionDao().get(it.serverId, it.userId, id) } },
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
            offline = { graph.connectivity.state.value == ConnectionState.Offline },
            fromServer = { seriesId -> graph.connectivity.guard { graph.api.episodes(seriesId, fields = emptyList()) } },
            downloaded = graph.downloadManager::downloadedEpisodes,
        )::invoke,
        // Which episodes can be played changes with the connection, also while one plays.
        neighbourRefresh = graph.connectivity.state.map { it == ConnectionState.Offline }.distinctUntilChanged().drop(1).map { },
    )
}

/**
 * Waits, at most [AppGraph.REPORTS_WAIT_MS], for playback reports still on their way to the server,
 * so a screen shown after the player reads the new position. Other pending work (a player shutting
 * down) isn't waited for.
 */
suspend fun AppGraph.awaitPlaybackReports() {
    withTimeoutOrNull(AppGraph.REPORTS_WAIT_MS) { playbackReports.flush() }
}

package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.playback.PlaybackReporter
import dev.jellyfinrust.client.playback.PlaybackSourceResolver
import kotlin.time.Clock

/** The player screen's model, wired to the app's repositories, the platform's player and its window. */
fun playerModel(graph: AppGraph, itemId: String): PlayerModel {
    val session = { graph.sessionRepository.session.value }
    return PlayerModel(
        itemId = itemId,
        resolver = PlaybackSourceResolver(graph.libraryRepository, session, graph.clientInfo),
        createPlayer = graph.platform::createVideoPlayer,
        reporter = PlaybackReporter(
            graph.api, graph.database.playbackPositionDao(), graph.connectivity, session,
            clock = { Clock.System.now().toEpochMilliseconds() },
            queue = graph.playbackReports, // pending work, so quitting right after closing the player still sends the stop report
        ),
        window = graph.platform.windowController,
        cleanup = graph.pendingScope, // libmpv is shut down properly even when the app quits during playback
    )
}

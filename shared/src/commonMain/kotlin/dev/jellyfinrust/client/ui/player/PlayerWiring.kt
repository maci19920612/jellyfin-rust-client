package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.playback.PlaybackSourceResolver

/** The player screen's model, wired to the app's repositories and the platform's player. */
fun playerModel(graph: AppGraph, itemId: String): PlayerModel = PlayerModel(
    itemId = itemId,
    resolver = PlaybackSourceResolver(graph.libraryRepository, { graph.sessionRepository.session.value }, graph.clientInfo),
    createPlayer = graph.platform::createVideoPlayer,
)

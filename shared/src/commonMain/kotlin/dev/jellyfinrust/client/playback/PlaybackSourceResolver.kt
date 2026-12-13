package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.authorizationHeader
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.Session

/** Everything the player needs to start an item. */
data class ResolvedPlayback(
    val item: BaseItemDto,
    val source: PlaybackSource,
    val subtitles: List<ExternalSubtitle>,
    val startPositionMs: Long,
    val mediaSourceId: String?,
)

fun interface PlaybackResolver {
    suspend fun resolve(itemId: String): ResolvedPlayback
}

/**
 * Picks what to play for an item: the server's original file, with the token in a header (never in
 * the URL), its external subtitles, and where to start.
 */
class PlaybackSourceResolver(
    private val items: ItemSource,
    private val session: () -> Session?,
    private val clientInfo: ClientInfo,
) : PlaybackResolver {
    override suspend fun resolve(itemId: String): ResolvedPlayback {
        val item = items.item(itemId)
        val s = session() ?: throw ApiException.Unauthorized()
        val mediaSource = item.mediaSources?.firstOrNull()
        val subtitles = mediaSource?.mediaStreams.orEmpty()
            .filter { it.type == "Subtitle" && it.isExternal }
            .map {
                ExternalSubtitle(
                    uri = ApiUrls.subtitle(s.serverUrl, item.id, mediaSource!!.id, it.index, ApiUrls.subtitleFormat(it.codec)),
                    title = it.title ?: it.displayTitle,
                    language = it.language,
                )
            }
        return ResolvedPlayback(
            item = item,
            source = PlaybackSource.Remote(
                ApiUrls.stream(s.serverUrl, item.id, mediaSource?.id),
                mapOf("Authorization" to authorizationHeader(clientInfo, s.token)),
            ),
            subtitles = subtitles,
            startPositionMs = item.userData?.let { if (it.played) 0 else it.playbackPositionTicks / TICKS_PER_MS } ?: 0,
            mediaSourceId = mediaSource?.id,
        )
    }

    private companion object {
        const val TICKS_PER_MS = 10_000L
    }
}

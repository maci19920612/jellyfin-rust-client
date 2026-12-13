package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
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
 * Picks what to play for an item: the server's original file, its external subtitles, and where
 * to start (the server's position for a streamed item). The player fetches them with the token in
 * their `ApiKey` parameter, never in a header: a redirect elsewhere (a .strm file, a CDN) doesn't
 * take the query along, while the player would send its headers there too.
 */
class PlaybackSourceResolver(
    private val items: ItemSource,
    private val session: () -> Session?,
) : PlaybackResolver {
    override suspend fun resolve(itemId: String): ResolvedPlayback {
        val item = items.item(itemId)
        val s = session() ?: throw ApiException.Unauthorized()
        val mediaSource = item.mediaSources?.firstOrNull()
        val subtitles = mediaSource?.mediaStreams.orEmpty()
            .filter { it.type == "Subtitle" && it.isExternal }
            .mapNotNull {
                val url = ApiUrls.subtitle(s.serverUrl, item.id, mediaSource!!.id, it.index, ApiUrls.subtitleFormat(it.codec))
                ExternalSubtitle(
                    uri = ApiUrls.withApiKey(url, s.serverUrl, s.token) ?: return@mapNotNull null, // left out
                    title = it.title ?: it.displayTitle,
                    language = it.language,
                )
            }
        val stream = ApiUrls.withApiKey(ApiUrls.stream(s.serverUrl, item.id, mediaSource?.id), s.serverUrl, s.token)
            ?: throw ApiException.InvalidResponse(IllegalArgumentException("The item's id leads outside the server"))
        return ResolvedPlayback(
            item = item,
            source = PlaybackSource.Remote(stream),
            subtitles = subtitles,
            startPositionMs = chooseStartPositionMs(local = null, server = item.userData),
            mediaSourceId = mediaSource?.id,
        )
    }
}

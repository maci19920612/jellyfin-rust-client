package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.authorizationHeader
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.Session
import io.ktor.http.Url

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
 * the URL), its external subtitles, and where to start (the server's position for a streamed item).
 *
 * A stream the server redirects to another origin (a .strm file, a CDN) is opened there without the
 * token, and its subtitles, which need the token, are downloaded here and handed over as they are.
 */
class PlaybackSourceResolver(
    private val items: ItemSource,
    private val session: () -> Session?,
    private val clientInfo: ClientInfo,
    private val redirects: SameOriginRedirects,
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
        val auth = mapOf("Authorization" to authorizationHeader(clientInfo, s.token))
        val streamUrl = ApiUrls.stream(s.serverUrl, item.id, mediaSource?.id)
        val source = redirects.resolve(PlaybackSource.Remote(streamUrl, auth))
        val elsewhere = !sameOrigin(Url(source.url), Url(streamUrl))
        return ResolvedPlayback(
            item = item,
            source = source,
            subtitles = if (elsewhere) subtitles.mapNotNull { downloaded(it, auth) } else subtitles,
            startPositionMs = chooseStartPositionMs(local = null, server = item.userData),
            mediaSourceId = mediaSource?.id,
        )
    }

    /** The subtitle with its file, or `null` (left out) when it can't be had. */
    private suspend fun downloaded(subtitle: ExternalSubtitle, auth: Map<String, String>): ExternalSubtitle? {
        val bytes = try {
            redirects.download(subtitle.uri, auth, MAX_SUBTITLE_BYTES)
        } catch (_: ApiException) {
            null
        }
        return bytes?.let { subtitle.copy(content = it) }
    }

    private companion object {
        /** Larger subtitle files are left out: they would sit in memory twice over. */
        const val MAX_SUBTITLE_BYTES = 4L * 1024 * 1024
    }
}

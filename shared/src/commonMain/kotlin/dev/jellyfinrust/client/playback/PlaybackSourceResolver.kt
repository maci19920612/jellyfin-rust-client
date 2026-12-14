package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.db.PlaybackPositionEntity
import dev.jellyfinrust.client.download.LocalMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Everything the player needs to start an item. */
data class ResolvedPlayback(
    val item: BaseItemDto,
    val source: PlaybackSource,
    val subtitles: List<ExternalSubtitle>,
    val startPositionMs: Long,
    val mediaSourceId: String?,
    /** The server's streams of the file, which name the player's audio and subtitle tracks. */
    val streams: List<MediaStream> = emptyList(),
    /** The web's subtitle preferences, which decide which subtitle (if any) playback starts on. */
    val subtitlePrefs: SubtitlePrefs = SubtitlePrefs(),
    /** The seek bar's preview sheets; none for a download (they are not saved with it) or an item without any. */
    val trickplay: Trickplay? = null,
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
    /** The finished download of an item, played instead of the stream. */
    private val local: suspend (itemId: String) -> LocalMedia? = { null },
    /** Where the item was left on this device, kept while offline. */
    private val localPosition: suspend (itemId: String) -> PlaybackPositionEntity? = { null },
    /** The user's subtitle preferences from the server; they are optional, so a failure means the defaults. */
    private val subtitlePrefs: suspend () -> SubtitlePrefs = { SubtitlePrefs() },
) : PlaybackResolver {
    override suspend fun resolve(itemId: String): ResolvedPlayback {
        local(itemId)?.let { return resolveDownloaded(itemId, it) }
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
                    index = it.index,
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
            streams = mediaSource?.mediaStreams.orEmpty(),
            subtitlePrefs = prefs(),
            trickplay = trickplayOf(item, s.serverUrl, mediaSource?.id),
        )
    }

    /**
     * A download plays from its file, with or without the server. The server's copy of the item,
     * when it answers in time, has the latest position; otherwise the one saved with the download.
     */
    private suspend fun resolveDownloaded(itemId: String, media: LocalMedia): ResolvedPlayback {
        val fresh = if (session() == null) null else try {
            withTimeoutOrNull(ONLINE_WAIT_MS) { items.item(itemId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // offline, or the server is unwell: the download needs neither
        }
        val item = fresh ?: media.item
        return ResolvedPlayback(
            item = item,
            source = PlaybackSource.Local(media.path),
            subtitles = media.subtitles.map { ExternalSubtitle(it.path, it.title, it.language, it.index) },
            startPositionMs = chooseStartPositionMs(local = localPosition(itemId), server = item.userData),
            mediaSourceId = item.mediaSources?.firstOrNull()?.id,
            // The ones saved with the download; an older download has none, so the server's will do.
            streams = media.streams.ifEmpty { fresh?.mediaSources?.firstOrNull()?.mediaStreams.orEmpty() },
            subtitlePrefs = if (fresh != null) prefs() else SubtitlePrefs(), // the server is out of reach when the item didn't come
        )
    }

    private suspend fun prefs(): SubtitlePrefs = try {
        withTimeoutOrNull(ONLINE_WAIT_MS) { subtitlePrefs() } ?: SubtitlePrefs()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SubtitlePrefs()
    }

    private companion object {
        /** How long a download waits for the server's position before playing from its own. */
        const val ONLINE_WAIT_MS = 3_000L
    }
}

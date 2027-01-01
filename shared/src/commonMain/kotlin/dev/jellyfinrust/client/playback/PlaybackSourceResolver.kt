package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.api.PlaybackInfoRequest
import dev.jellyfinrust.client.api.PlaybackInfoResponse
import dev.jellyfinrust.client.data.isUnderServer
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.db.PlaybackPositionEntity
import dev.jellyfinrust.client.download.LocalMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    /** What the reports call the way this plays (`PlayMethod`). */
    val playMethod: PlayMethod = PlayMethod.DirectPlay,
    /** The server's id of this play (it is in a transcode's URL); null when the server gave none, and the reports make one. */
    val playSessionId: String? = null,
    /** The audio track a transcode was asked for: it carries that one only. Null for a direct play, where the player has every track. */
    val audioStreamIndex: Int? = null,
    /**
     * Where a transcode's own timeline starts in the file: the server starts it at the position asked for, and the player
     * counts from 0 there. Always 0 for a direct play.
     */
    val streamOffsetMs: Long = 0,
    /** A transcode side-loads only the subtitle in use (and the sidecar files); the file's other text subtitles, which a pick would load by restarting the stream. */
    val unloadedSubtitles: List<MediaStream> = emptyList(),
    /** The segments saved with a download, which count until the server has answered; a stream has none. */
    val savedSegments: List<MediaSegment> = emptyList(),
)

/** How an item reaches the player, in the words of Jellyfin's playback reports. */
enum class PlayMethod(val wire: String) {
    /** The original file as it is. */
    DirectPlay("DirectPlay"),

    /** The original file, as the server's DirectStreamUrl gives it. */
    DirectStream("DirectStream"),

    /** The server's HLS transcode. */
    Transcode("Transcode"),
}

/** What the user or the player asks of a play beyond the item: another audio track, or a way out of a file the device failed to decode. */
data class PlaybackChoice(
    val audioStreamIndex: Int? = null,
    /** The player could not decode what direct play gave: the server is asked to transcode, and this item is from now on. */
    val afterDecodeFailure: Boolean = false,
    /** Start here (in the file) instead of at the item's resume point; 0 starts over. A transcode is started there by the server. */
    val startPositionMs: Long? = null,
    /** The embedded subtitle a transcode loads as a file, when [keepSubtitle] (the user's choice, off included when null); otherwise the web's preferences pick it. */
    val subtitleStreamIndex: Int? = null,
    val keepSubtitle: Boolean = false,
    /** The media source the stream indexes are of, when another device named them: they mean nothing in another version of the item. Null: this one's. */
    val tracksOf: String? = null,
) {
    /** The choice for [mediaSourceId]: without the tracks if they are another version's. */
    fun of(mediaSourceId: String?): PlaybackChoice =
        if (tracksOf == null || mediaSourceId == null || tracksOf == mediaSourceId) this
        else copy(audioStreamIndex = null, subtitleStreamIndex = null, keepSubtitle = false)
}

fun interface PlaybackResolver {
    suspend fun resolve(itemId: String): ResolvedPlayback

    suspend fun resolveWith(itemId: String, choice: PlaybackChoice): ResolvedPlayback = resolve(itemId)
}

/** How a play asks the server what it may do: the call, the bitrate to ask for, and the device's profile for that bitrate. */
class PlaybackNegotiation(
    val playbackInfo: suspend (itemId: String, request: PlaybackInfoRequest) -> PlaybackInfoResponse,
    val bitrateLimit: suspend () -> Long,
    val profile: (maxStreamingBitrate: Long) -> DeviceProfile,
    /** The largest picture (width, height) the device decodes, which a transcode is scaled down to; null: no limit. */
    val maxVideoSize: () -> Pair<Int, Int>? = { null },
)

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
    /** The user's stored subtitle preferences (see [SubtitlePrefsStore]): a read on this device, never the network. A failure means the defaults. */
    private val subtitlePrefs: suspend () -> SubtitlePrefs = { SubtitlePrefs() },
    /** Asks the server what the device may do with the item; without it (or when it fails) the original file plays. */
    private val negotiation: PlaybackNegotiation? = null,
    /** Items the device failed to decode when played as they are: they are transcoded from then on. The app keeps it between plays. */
    private val failedToDecode: MutableSet<String> = HashSet(),
) : PlaybackResolver {
    override suspend fun resolve(itemId: String): ResolvedPlayback = resolveWith(itemId, PlaybackChoice())

    override suspend fun resolveWith(itemId: String, choice: PlaybackChoice): ResolvedPlayback {
        local(itemId)?.let { return resolveDownloaded(itemId, it) }
        val item = items.item(itemId)
        val s = session() ?: throw ApiException.Unauthorized()
        val mediaSource = item.mediaSources?.firstOrNull()
        val streams = mediaSource?.mediaStreams.orEmpty()
        val tracks = choice.of(mediaSource?.id)
        if (choice.afterDecodeFailure) failedToDecode += item.id
        val plan = negotiate(item, mediaSource, s, tracks, force = item.id in failedToDecode)
        val original = ApiUrls.withApiKey(ApiUrls.stream(s.serverUrl, item.id, mediaSource?.id), s.serverUrl, s.token)
        val method = if (plan != null) plan.method else PlayMethod.DirectPlay
        val transcoding = method == PlayMethod.Transcode
        val startMs = choice.startPositionMs ?: chooseStartPositionMs(local = null, server = item.userData)
        // The server starts a transcode where it is asked to: the player can only seek within what has been sent.
        val offsetMs = if (transcoding) startMs else 0L
        val shift = if (offsetMs > 0) "StartTimeTicks=${offsetMs * TICKS_PER_MS}" else null
        val size = if (transcoding) negotiation?.maxVideoSize?.let { withContext(Dispatchers.Default) { it() } } else null
        val url = plan?.url?.let { link ->
            if (!transcoding) return@let link
            var out = link
            fun add(param: String) { out += (if ('?' in out) "&" else "?") + param }
            // A picture larger than the device decodes is scaled down (unless the link says a size); any size turns off the server's H.264 stream copy, so a picture that fits asks for none.
            if (size != null && exceeds(streams, size)) out = boundedTo(out, fittedSize(streams, size))
            if (shift != null) add(shift)
            out
        }
            ?: original ?: throw ApiException.InvalidResponse(IllegalArgumentException("The item's id leads outside the server"))
        fun externalOf(stream: MediaStream): ExternalSubtitle? {
            val delivered = plan?.deliveryUrls?.get(stream.index)?.let { withToken(absolute(it, s.serverUrl), s) }
            val file = delivered ?: mediaSource?.let { ApiUrls.subtitle(s.serverUrl, item.id, it.id, stream.index, if (stream.isExternal) ApiUrls.subtitleFormat(stream.codec) else "vtt") }
                ?.let { ApiUrls.withApiKey(it, s.serverUrl, s.token) }
            return ExternalSubtitle(file?.let { if (shift != null) it + (if ('?' in it) "&" else "?") + shift else it } ?: return null, stream.title ?: stream.displayTitle, stream.language, stream.index)
        }
        // A transcode carries no subtitle tracks of the file. Its sidecar files load as ever; of the embedded text subtitles only the one
        // in use does (each is an extraction of the whole file on the server), and a pick of another restarts the stream with it.
        val prefs = prefs()
        val textual = streams.filter { it.type == "Subtitle" && (it.isExternal || it.codec?.lowercase() in TEXT_SUBTITLES) }
        // The default is picked among what a transcode can show (as the model picks among the streams it is given): a picture subtitle is not a candidate.
        val active = if (tracks.keepSubtitle) tracks.subtitleStreamIndex else defaultSubtitleIndex(streams.filter { it.type != "Subtitle" || it in textual }, prefs)
        val loaded = if (transcoding) textual.filter { it.isExternal || it.index == active } else streams.filter { it.type == "Subtitle" && it.isExternal }
        val unloaded = if (transcoding) textual.filter { it !in loaded } else emptyList()
        val shown = if (transcoding) {
            streams.filter { it.type != "Subtitle" || it in textual }.map { if (it in loaded) it.copy(isExternal = true) else it }
        } else streams
        val subtitles = loaded.mapNotNull(::externalOf)
        return ResolvedPlayback(
            item = item,
            source = PlaybackSource.Remote(url),
            subtitles = subtitles,
            // Where the item was left, whatever the stream starts at: a restart or a seek only moves the stream.
            startPositionMs = chooseStartPositionMs(local = null, server = item.userData),
            mediaSourceId = mediaSource?.id,
            streams = shown,
            subtitlePrefs = prefs,
            trickplay = trickplayOf(item, s.serverUrl, mediaSource?.id),
            playMethod = method,
            playSessionId = plan?.playSessionId,
            audioStreamIndex = if (transcoding) plan?.audioStreamIndex else null,
            streamOffsetMs = offsetMs,
            unloadedSubtitles = unloaded,
        )
    }

    private class Plan(
        val method: PlayMethod,
        val url: String?,
        val playSessionId: String?,
        val audioStreamIndex: Int?,
        val deliveryUrls: Map<Int, String>,
    )

    /**
     * What the server answers to PlaybackInfo for this device, as a plan; null when it can't be asked or says nothing usable
     * (no such call, a failure, flags it doesn't give), which plays the original file as ever.
     */
    private suspend fun negotiate(item: BaseItemDto, source: MediaSourceInfo?, s: Session, choice: PlaybackChoice, force: Boolean): Plan? {
        val n = negotiation ?: return null
        val info = try {
            val limit = n.bitrateLimit()
            // Listing the device's codecs takes a moment: not on the thread that draws.
            val profile = withContext(Dispatchers.Default) { n.profile(limit) }
            val audio = choice.audioStreamIndex ?: defaultAudioIndex(source?.mediaStreams.orEmpty())
            n.playbackInfo(
                item.id,
                PlaybackInfoRequest(
                    deviceProfile = profile,
                    maxStreamingBitrate = limit,
                    audioStreamIndex = audio,
                    mediaSourceId = source?.id,
                    enableDirectPlay = if (force) false else null,
                    enableDirectStream = if (force) false else null,
                    allowVideoStreamCopy = if (force) false else null,
                    allowAudioStreamCopy = if (force) false else null,
                ),
            ) to audio
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        val (response, audio) = info
        val answered = response.mediaSources.firstOrNull { it.id == source?.id } ?: response.mediaSources.firstOrNull() ?: return null
        val deliveries = answered.mediaStreams
            .filter { it.deliveryMethod.equals("External", ignoreCase = true) && it.deliveryUrl != null }
            .associate { it.index to it.deliveryUrl!! }
        val transcode = answered.transcodingUrl?.let { withToken(absolute(it, s.serverUrl), s) }
        fun plan(method: PlayMethod, url: String?) = Plan(method, url, response.playSessionId, audio, deliveries)
        return when {
            // A server that ignores the flags still offers direct play: after a failure only the transcode will do.
            force -> if (transcode != null) plan(PlayMethod.Transcode, transcode) else plan(PlayMethod.DirectPlay, null)
            answered.supportsDirectPlay == true -> plan(PlayMethod.DirectPlay, null)
            answered.supportsDirectStream == true ->
                answered.directStreamUrl?.let { withToken(absolute(it, s.serverUrl), s) }?.let { plan(PlayMethod.DirectStream, it) }
                    ?: plan(PlayMethod.DirectPlay, null)
            answered.supportsDirectPlay == false && transcode != null -> plan(PlayMethod.Transcode, transcode)
            else -> plan(PlayMethod.DirectPlay, null) // the server didn't say: the original, with the session it gave
        }
    }

    /**
     * [link] with its MaxWidth and MaxHeight brought down to [size], or added: upstream Jellyfin copies the profile's orientation-free
     * bound (1920 x 1920) into the link. A smaller size the link asks for stays.
     */
    private fun boundedTo(link: String, size: Pair<Int, Int>): String {
        val base = link.substringBefore('?')
        val params = if ('?' in link) link.substringAfter('?').split('&').toMutableList() else mutableListOf()
        var width = false
        var height = false
        for (i in params.indices) {
            val name = params[i].substringBefore('=')
            val limit = when (name.lowercase()) {
                "maxwidth" -> size.first.also { width = true }
                "maxheight" -> size.second.also { height = true }
                else -> continue
            }
            val asked = params[i].substringAfter('=', "").toIntOrNull()
            if (asked == null || asked > limit) params[i] = "$name=$limit"
        }
        if (!width) params += "MaxWidth=${size.first}"
        if (!height) params += "MaxHeight=${size.second}"
        return base + "?" + params.joinToString("&")
    }

    /** The picture's size as it is shown: the stored one turned for a rotation of 90 or 270 degrees (upstream rotates before it scales; rust-impl sends none). */
    private fun displayedSize(streams: List<MediaStream>): Pair<Int, Int>? {
        val video = streams.firstOrNull { it.type == "Video" } ?: return null
        val w = video.width ?: return null
        val h = video.height ?: return null
        return if (kotlin.math.abs(video.rotation ?: 0) % 180 == 90) h to w else w to h
    }

    /**
     * The size to ask a transcode for: the picture fitted into [size] (turned round for a portrait one) keeping its shape, as a width
     * and a height. The server scales by height only, so a height that already keeps the width inside the bound lands inside it.
     */
    private fun fittedSize(streams: List<MediaStream>, size: Pair<Int, Int>): Pair<Int, Int> {
        val (w, h) = displayedSize(streams) ?: return size
        val box = if (h > w) size.second to size.first else size
        val fitted = (box.first.toLong() * h / w).coerceAtMost(box.second.toLong()).toInt() and 1.inv()
        return box.first to fitted.coerceAtLeast(2)
    }

    /** Whether the video is known to be larger than [size] (width, height) as shown, either way round; a picture of unknown size is not. */
    private fun exceeds(streams: List<MediaStream>, size: Pair<Int, Int>): Boolean {
        val (w, h) = displayedSize(streams) ?: return false
        return !((w <= size.first && h <= size.second) || (w <= size.second && h <= size.first))
    }

    /** The server's own URL for [url] (they are usually a path), or null for one that points anywhere else. */
    private fun absolute(url: String, serverUrl: String): String? {
        val full = if (url.startsWith("/")) serverUrl.trimEnd('/') + url else url
        return full.takeIf { isUnderServer(it, serverUrl) }
    }

    /** [url] ready to fetch: a link that has its own token (a stream token, covering this item alone) needs none; others get the session's as ApiKey. */
    private fun withToken(url: String?, s: Session): String? {
        url ?: return null
        val lower = url.lowercase()
        return if ("stream_token=" in lower || "api_key=" in lower || "apikey=" in lower) url else ApiUrls.withApiKey(url, s.serverUrl, s.token)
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
            subtitlePrefs = prefs(),
            savedSegments = mediaSegments(media.segments),
        )
    }

    private suspend fun prefs(): SubtitlePrefs = try {
        subtitlePrefs()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SubtitlePrefs()
    }

    private companion object {
        const val TICKS_PER_MS = 10_000L

        /** The subtitle codecs the server can turn into a text file. */
        val TEXT_SUBTITLES = setOf("subrip", "srt", "ass", "ssa", "webvtt", "vtt", "mov_text", "text")

        /** How long a download waits for the server's position before playing from its own. */
        const val ONLINE_WAIT_MS = 3_000L
    }
}

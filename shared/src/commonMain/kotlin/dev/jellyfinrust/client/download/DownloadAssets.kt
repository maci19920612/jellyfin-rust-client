package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.authorizationHeader
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.Owner
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.io.buffered
import kotlinx.io.files.FileSystem
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * What a download needs besides the media file to browse and play offline: the item's poster
 * (an episode's thumbnail), its series and season posters, and its external subtitles. Each asset
 * is best effort: a failure is logged and the others still load.
 */
class DownloadAssets(
    private val http: HttpClient,
    private val dirs: AppDirs,
    private val clientInfo: ClientInfo,
    private val fs: FileSystem = SystemFileSystem,
) {
    suspend fun fetch(session: Session, stored: StoredItem, seriesId: String?) {
        val owner = Owner(session.serverId, session.userId)
        val auth = authorizationHeader(clientInfo, session.token)
        val base = session.serverUrl
        val item = stored.item
        val isEpisode = item.type == "Episode"
        // Episodes keep their 16:9 thumbnail at its own shape; everything else is a 2:3 poster.
        bestEffort("poster of ${item.id}") {
            saveImage(auth, dirs.imageFile(owner, item.id), ApiUrls.image(base, item.id, tag = item.imageTags["Primary"], fillWidth = POSTER_WIDTH, fillHeight = if (isEpisode) null else POSTER_HEIGHT))
        }
        if (seriesId != null) {
            bestEffort("poster of series $seriesId") {
                saveImage(auth, dirs.imageFile(owner, seriesId), ApiUrls.image(base, seriesId, tag = item.seriesPrimaryImageTag, fillWidth = POSTER_WIDTH, fillHeight = POSTER_HEIGHT))
            }
        }
        item.seasonId?.let { seasonId ->
            bestEffort("poster of season $seasonId") {
                saveImage(auth, dirs.imageFile(owner, seasonId), ApiUrls.image(base, seasonId, tag = null, fillWidth = POSTER_WIDTH, fillHeight = POSTER_HEIGHT))
            }
        }
        val mediaSourceId = stored.mediaSourceId ?: return
        for (sub in stored.subtitles) {
            bestEffort("subtitle ${sub.index} of ${item.id}") {
                val format = ApiUrls.subtitleFormat(sub.codec)
                val saved = save(auth, ApiUrls.subtitle(base, item.id, mediaSourceId, sub.index, format)) { response ->
                    // Some servers (../rust-impl) answer WebVTT whatever format was asked for.
                    val vtt = response.headers[HttpHeaders.ContentType]?.startsWith("text/vtt", ignoreCase = true) == true
                    dirs.subtitleFile(owner, item.id, sub.index, if (vtt) "vtt" else format)
                }
                // Only once the new copy is in place: one that fails to arrive must not cost the copy saved before.
                if (saved != null) {
                    SUBTITLE_EXTENSIONS.map { dirs.subtitleFile(owner, item.id, sub.index, it) }
                        .filter { it.toString() != saved.toString() }
                        .forEach { fs.delete(it, mustExist = false) }
                }
            }
        }
    }

    private suspend fun saveImage(auth: String, target: Path, url: String) {
        if (fs.exists(target)) return // a series or season poster another episode already saved
        save(auth, url) { target }
    }

    /**
     * Streams [url] to a temporary file and moves it to the path [target] picks from the response.
     * Returns that path once the file is in place, or null if the server had nothing to send.
     */
    private suspend fun save(auth: String, url: String, target: (HttpResponse) -> Path): Path? =
        http.prepareGet(url) { header(HttpHeaders.Authorization, auth) }.execute { response ->
            if (!response.status.isSuccess()) {
                println("Download asset skipped: $url answered ${response.status.value}")
                return@execute null
            }
            val path = target(response)
            val tmp = Path(path.parent!!, path.name + ".tmp")
            fs.createDirectories(path.parent!!)
            var moved = false
            try {
                fs.sink(tmp).buffered().use { sink ->
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val n = channel.readAvailable(buffer, 0, buffer.size)
                        if (n < 0) break
                        sink.write(buffer, 0, n)
                    }
                }
                fs.atomicMove(tmp, path)
                moved = true
            } finally {
                if (!moved) {
                    try {
                        fs.delete(tmp, mustExist = false)
                    } catch (_: Exception) {
                    }
                }
            }
            path
        }

    private suspend fun bestEffort(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("Couldn't save the $what: ${e.message}")
        }
    }

    companion object {
        const val POSTER_WIDTH = 300
        const val POSTER_HEIGHT = 450
        private const val BUFFER_SIZE = 8 * 1024
        /** Every extension a subtitle can be stored with, to find it again. */
        val SUBTITLE_EXTENSIONS = listOf("vtt", "srt", "ass", "ssa")
    }
}

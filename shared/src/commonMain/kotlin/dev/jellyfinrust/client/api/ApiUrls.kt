package dev.jellyfinrust.client.api

import dev.jellyfinrust.client.data.isUnderServer
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart

/** URLs the client hands to image loaders, the player and the downloader. */
object ApiUrls {
    fun image(
        base: String,
        itemId: String,
        type: String = "Primary",
        tag: String?,
        fillWidth: Int,
        fillHeight: Int? = null,
        quality: Int = 80,
    ): String = buildString {
        append(base).append("/Items/").append(itemId.encodeURLPathPart()).append("/Images/").append(type)
        append("?fillWidth=").append(fillWidth)
        if (fillHeight != null) append("&fillHeight=").append(fillHeight)
        append("&quality=").append(quality)
        if (tag != null) append("&tag=").append(tag.encodeURLParameter())
    }

    /**
     * [url] with the token in its `ApiKey` parameter, for a URL fetched by something that can't be
     * trusted with an Authorization header: mpv sends its headers on every request, redirects to
     * other hosts included, while a redirect target never gets the original URL's query.
     *
     * `null` unless [url] is under [serverUrl] (its origin and path, see [isUnderServer]): an id
     * with `..` in it must not take the token to another app on the same host.
     */
    fun withApiKey(url: String, serverUrl: String, token: String): String? {
        if (!isUnderServer(url, serverUrl)) return null
        return url + (if ('?' in url) "&" else "?") + "ApiKey=" + token.encodeURLParameter()
    }

    fun stream(base: String, itemId: String, mediaSourceId: String?): String = buildString {
        append(base).append("/Videos/").append(itemId.encodeURLPathPart()).append("/stream?static=true")
        if (mediaSourceId != null) append("&mediaSourceId=").append(mediaSourceId.encodeURLParameter())
    }

    fun subtitle(base: String, itemId: String, mediaSourceId: String, index: Int, format: String): String =
        "$base/Videos/${itemId.encodeURLPathPart()}/${mediaSourceId.encodeURLPathPart()}/Subtitles/$index/Stream.$format"

    /** The file format to fetch an external subtitle in, from its codec name. */
    fun subtitleFormat(codec: String?): String = when (codec?.lowercase()) {
        "ass" -> "ass"
        "ssa" -> "ssa"
        "webvtt", "vtt" -> "vtt"
        else -> "srt"
    }
}

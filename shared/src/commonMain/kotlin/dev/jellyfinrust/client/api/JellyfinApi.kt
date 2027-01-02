package dev.jellyfinrust.client.api

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import dev.jellyfinrust.client.data.appendPage
import dev.jellyfinrust.client.playback.SubtitlePrefs
import dev.jellyfinrust.client.playback.subtitlePrefsOf
import kotlinx.serialization.json.JsonPrimitive
import dev.jellyfinrust.client.data.sameOrigin
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlinx.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.serializer

/**
 * The Jellyfin calls this client makes. Every call throws [ApiException] on failure. When the
 * server rejects the session's token, [onUnauthorized] runs before the call throws.
 */
class JellyfinApi(
    private val http: HttpClient,
    private val clientInfo: ClientInfo,
    private val onUnauthorized: suspend (rejected: Credentials) -> Unit = {},
    /** Where responses are read and parsed: never the UI thread, since big lists take a while. */
    private val decodeContext: CoroutineContext = Dispatchers.Default,
    /** How long a playback report or command, and a logout, may take; only tests shorten them. */
    private val reportTimeoutMs: Long = REPORT_TIMEOUT_MS,
    private val logoutTimeoutMs: Long = LOGOUT_TIMEOUT_MS,
    private val credentials: () -> Credentials?,
) {
    suspend fun publicInfo(baseUrl: String): PublicSystemInfo = resolveServer(baseUrl).info

    /**
     * Finds the server at [baseUrl], following redirects (for example http to https), and returns
     * the base URL the server actually answered on.
     */
    suspend fun resolveServer(baseUrl: String): ResolvedServer {
        var finalUrl: Url? = null
        val info = call(PublicSystemInfo.serializer(), rejected = null) {
            http.get("$baseUrl/System/Info/Public") {
                auth(null)
                // Room for slow DNS, TLS and a redirect on a weak link; a dead host still fails at connect.
                timeout { requestTimeoutMillis = RESOLVE_TIMEOUT_MS }
            }.also { finalUrl = it.call.request.url }
        }
        return ResolvedServer(baseAfterRedirect(baseUrl, finalUrl), info)
    }

    /** `scheme://host[:port]`, with IPv6 hosts bracketed and default ports left out. */
    private fun originOf(url: Url): String = buildString {
        val host = url.host
        append(url.protocol.name).append("://").append(if (":" in host && !host.startsWith("[")) "[$host]" else host)
        if (url.port != url.protocol.defaultPort) append(':').append(url.port)
    }

    /** The base URL a redirected `/System/Info/Public` request ended up under. */
    private fun baseAfterRedirect(original: String, final: Url?): String {
        if (final == null) return original
        val path = final.encodedPath.trimEnd('/')
        val endpoint = "/System/Info/Public"
        val origin = originOf(final)
        return if (path.endsWith(endpoint, ignoreCase = true)) {
            origin + path.dropLast(endpoint.length)
        } else {
            // Redirected somewhere unexpected: keep the new origin with the path the user gave.
            origin + Url(original).encodedPath.trimEnd('/')
        }
    }

    /**
     * Posts the credentials. A redirect is followed only within the same scheme, host and port and
     * only to another `/Users/AuthenticateByName`, so the password never goes to an address the user
     * didn't type. The result carries the base URL sign-in finally answered under.
     */
    suspend fun authenticate(baseUrl: String, username: String, password: String): Authenticated {
        val body = ApiJson.encodeToString(AuthenticateRequest(username, password))
        var base = baseUrl
        var lastStatus = 0
        repeat(MAX_POST_REDIRECTS + 1) {
            val target = base + AUTHENTICATE_PATH
            var location: String? = null
            try {
                val result = call(AuthenticationResult.serializer(), rejected = null) {
                    http.post(target) {
                        auth(null)
                        jsonBody(body)
                    }.also { if (it.status.value in 300..399) location = it.headers[HttpHeaders.Location] }
                }
                return Authenticated(result, base)
            } catch (e: ApiException.Http) {
                val next = location?.takeIf { e.status in 300..399 }?.let { URLBuilder(target).takeFrom(it).build() } ?: throw e
                val path = next.encodedPath
                if (!sameOrigin(next.toString(), target) || !path.endsWith(AUTHENTICATE_PATH, ignoreCase = true)) {
                    throw ApiException.RedirectedElsewhere(next.toString())
                }
                base = originOf(next) + path.dropLast(AUTHENTICATE_PATH.length)
                lastStatus = e.status
            }
        }
        throw ApiException.Http(lastStatus)
    }

    suspend fun userViews(): List<BaseItemDto> {
        val c = creds()
        return call(ItemsResult.serializer(), c) {
            http.get("${c.baseUrl}/UserViews") {
                auth(c.token)
                parameter("userId", c.userId)
            }
        }.items
    }

    suspend fun items(
        parentId: String,
        includeItemTypes: List<String>,
        startIndex: Int,
        limit: Int,
        fields: List<String>,
        sortBy: String = "SortName",
        sortOrder: String = "Ascending",
    ): ItemsResult {
        val c = creds()
        return call(serializer(), c) {
            http.get("${c.baseUrl}/Users/${c.userId.path()}/Items") {
                auth(c.token)
                parameter("ParentId", parentId)
                parameter("IncludeItemTypes", includeItemTypes.joinToString(","))
                parameter("Recursive", "true")
                parameter("SortBy", sortBy)
                parameter("SortOrder", sortOrder)
                parameter("StartIndex", startIndex)
                parameter("Limit", limit)
                parameter("Fields", fields.joinToString(","))
                parameter("ImageTypeLimit", 1)
                parameter("EnableImageTypes", "Primary,Backdrop")
            }
        }
    }

    /**
     * These items (in any order), with [fields], as a library page has them. Not every server
     * honours `Ids` (rust-impl ignores it and lists whatever comes first), so `Limit` caps the
     * answer at that many items and callers must check what came back.
     */
    suspend fun itemsByIds(ids: List<String>, fields: List<String>): ItemsResult {
        val c = creds()
        return call(serializer(), c) {
            http.get("${c.baseUrl}/Users/${c.userId.path()}/Items") {
                auth(c.token)
                parameter("Ids", ids.joinToString(","))
                parameter("Limit", ids.size)
                parameter("Fields", fields.joinToString(","))
                parameter("ImageTypeLimit", 1)
                parameter("EnableImageTypes", "Primary,Backdrop")
            }
        }
    }

    suspend fun item(itemId: String): BaseItemDto {
        val c = creds()
        return call(serializer(), c) {
            http.get("${c.baseUrl}/Users/${c.userId.path()}/Items/${itemId.path()}") { auth(c.token) }
        }
    }

    /**
     * The subtitle preferences the web client keeps in the user's display preferences, which decide
     * what the web starts on. The server answers with none for a user who never set any.
     */
    suspend fun subtitlePrefs(): SubtitlePrefs {
        val c = creds()
        val prefs = call(DisplayPreferencesDto.serializer(), c) {
            http.get("${c.baseUrl}/DisplayPreferences/usersettings") {
                auth(c.token)
                parameter("userId", c.userId)
                parameter("client", "web")
            }
        }
        return subtitlePrefsOf(prefs.customPrefs.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { k to it.content } }.toMap())
    }

    suspend fun seasons(seriesId: String): List<BaseItemDto> {
        val c = creds()
        return call(ItemsResult.serializer(), c) {
            http.get("${c.baseUrl}/Shows/${seriesId.path()}/Seasons") {
                auth(c.token)
                parameter("userId", c.userId)
            }
        }.items
    }

    /** One page of a season's episodes, or the series' when [seasonId] is null, with the fields a list shows. */
    suspend fun episodePage(
        seriesId: String,
        seasonId: String?,
        startIndex: Int,
        limit: Int,
        fields: List<String> = listOf("Overview"),
    ): ItemsResult {
        val c = creds()
        return call(ItemsResult.serializer(), c) {
            http.get("${c.baseUrl}/Shows/${seriesId.path()}/Episodes") {
                auth(c.token)
                parameter("userId", c.userId)
                if (seasonId != null) parameter("seasonId", seasonId)
                parameter("Fields", fields.joinToString(","))
                parameter("StartIndex", startIndex)
                parameter("Limit", limit)
            }
        }
    }

    suspend fun episodes(
        seriesId: String,
        seasonId: String? = null,
        fields: List<String> = listOf("Overview", "MediaSources"),
    ): List<BaseItemDto> {
        val c = creds()
        return call(ItemsResult.serializer(), c) {
            http.get("${c.baseUrl}/Shows/${seriesId.path()}/Episodes") {
                auth(c.token)
                parameter("userId", c.userId)
                if (seasonId != null) parameter("seasonId", seasonId)
                parameter("Fields", fields.joinToString(","))
            }
        }.items
    }

    /**
     * The episodes of a series (or of one season, specials listed in it included) that can be
     * downloaded ([isDownloadable]), a page at a time. The download queue and the buttons' counts both
     * list them here, so a count never promises an episode the queue would skip. [fields] come on top
     * of MediaSources, which the rule needs; images and user data are left out.
     */
    suspend fun downloadableEpisodes(
        seriesId: String,
        seasonId: String? = null,
        fields: List<String> = emptyList(),
        pageSize: Int = EPISODE_PAGE,
    ): List<BaseItemDto> {
        val c = creds()
        var listed = emptyList<BaseItemDto>()
        var start = 0
        while (true) {
            val page = call(ItemsResult.serializer(), c) {
                http.get("${c.baseUrl}/Shows/${seriesId.path()}/Episodes") {
                    auth(c.token)
                    parameter("userId", c.userId)
                    if (seasonId != null) parameter("seasonId", seasonId)
                    parameter("IsMissing", false)
                    parameter("StartIndex", start)
                    parameter("Limit", pageSize)
                    parameter("Fields", (listOf("MediaSources") + fields).distinct().joinToString(","))
                    parameter("EnableImages", false)
                    parameter("EnableUserData", false)
                }
            }
            val before = listed.size
            val paged = appendPage(listed, page, start, pageSize)
            listed = paged.items
            start = paged.nextStart
            // The library lists' end (an empty page, the total reached, or a short page only without a total:
            // a server may cap Limit), or a page of only repeats (a server ignoring StartIndex).
            if (paged.endReached || listed.size == before) return listed.filter { it.isDownloadable }
        }
    }

    /** The ids of [downloadableEpisodes], for the download buttons' counts. */
    suspend fun downloadableEpisodeIds(seriesId: String, seasonId: String? = null, pageSize: Int = EPISODE_PAGE): Set<String> =
        downloadableEpisodes(seriesId, seasonId, pageSize = pageSize).mapTo(LinkedHashSet()) { it.id }

    suspend fun resume(limit: Int = 12): List<BaseItemDto> {
        val c = creds()
        return call(ItemsResult.serializer(), c) {
            http.get("${c.baseUrl}/Users/${c.userId.path()}/Items/Resume") {
                auth(c.token)
                parameter("Limit", limit)
                parameter("MediaTypes", "Video")
                parameter("Fields", "ProductionYear")
            }
        }.items
    }

    /** The next episode to watch of each show in progress, as the web home's Next Up. */
    suspend fun nextUp(limit: Int = 16): List<BaseItemDto> {
        val c = creds()
        return call(ItemsResult.serializer(), c) {
            http.get("${c.baseUrl}/Shows/NextUp") {
                auth(c.token)
                parameter("UserId", c.userId)
                parameter("Limit", limit)
                parameter("Fields", "ProductionYear")
            }
        }.items
    }

    suspend fun latest(parentId: String, limit: Int = 16): List<BaseItemDto> {
        val c = creds()
        return call(ListSerializer(BaseItemDto.serializer()), c) {
            http.get("${c.baseUrl}/Users/${c.userId.path()}/Items/Latest") {
                auth(c.token)
                parameter("ParentId", parentId)
                parameter("Limit", limit)
                parameter("Fields", "ProductionYear")
            }
        }
    }

    /**
     * What the server lets this device do with an item: direct play, or a transcode link. Fails with
     * [ApiException.NotFound] on a server that has no such call; callers then play the original file.
     */
    suspend fun playbackInfo(itemId: String, request: PlaybackInfoRequest, timeoutMs: Long = PLAYBACK_INFO_TIMEOUT_MS): PlaybackInfoResponse {
        val c = creds()
        val body = ApiJson.encodeToString(PlaybackInfoRequest.serializer(), request)
        return call(PlaybackInfoResponse.serializer(), c) {
            http.post("${c.baseUrl}/Items/${itemId.path()}/PlaybackInfo") {
                auth(c.token)
                parameter("UserId", c.userId)
                timeout { requestTimeoutMillis = timeoutMs }
                jsonBody(body)
            }
        }
    }

    /**
     * The segments (intro, credits...) of a media source: another version of the item has other times. Fails with
     * [ApiException.NotFound] on a server that has no such call.
     */
    suspend fun mediaSegments(mediaSourceId: String): List<MediaSegmentDto> {
        val c = creds()
        return call(MediaSegmentsResult.serializer(), c) {
            http.get("${c.baseUrl}/MediaSegments/${mediaSourceId.path()}") { auth(c.token) }
        }.items
    }

    /**
     * Downloads [size] bytes from the server's bitrate test and returns how many arrived; they are read and dropped, never held.
     * Past [timeoutMs] it stops and returns what it has (not an error: that is how slow the link is), and the caller, which times it,
     * takes bytes over time.
     */
    suspend fun bitrateTestDownload(size: Int, timeoutMs: Long = BITRATE_TEST_TIMEOUT_MS): Long {
        val c = creds()
        return try {
            http.prepareGet("${c.baseUrl}/Playback/BitrateTest") {
                auth(c.token)
                parameter("Size", size)
                // The budget below ends the read; this only bounds a server that never answers at all.
                timeout { requestTimeoutMillis = timeoutMs * 2 }
            }.execute { response ->
                when {
                    response.status == HttpStatusCode.Unauthorized -> {
                        onUnauthorized(c)
                        throw ApiException.Unauthorized()
                    }
                    response.status == HttpStatusCode.NotFound -> throw ApiException.NotFound()
                    !response.status.isSuccess() -> throw ApiException.Http(response.status.value)
                }
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(BITRATE_TEST_CHUNK)
                var read = 0L
                withTimeoutOrNull(timeoutMs) {
                    while (true) {
                        val n = channel.readAvailable(buffer, 0, buffer.size)
                        if (n < 0) break
                        read += n
                    }
                }
                read
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException.Network(e)
        }
    }

    /** The playback reports go out as [session] (the one the playback started in), or the current one. */
    suspend fun reportStart(report: PlaybackReport, session: Credentials? = null) = report("/Sessions/Playing", report, session)

    suspend fun reportProgress(report: PlaybackReport, session: Credentials? = null) =
        report("/Sessions/Playing/Progress", report, session)

    suspend fun reportStopped(report: PlaybackReport, session: Credentials? = null) =
        report("/Sessions/Playing/Stopped", report, session)

    /** The sessions that were active in the last [activeWithinS] seconds, with what they play: the user's own, or everyone's for an admin. */
    suspend fun sessions(deviceId: String? = null, activeWithinS: Int = SESSION_ACTIVE_S): List<SessionInfoDto> {
        val c = creds()
        return call(ListSerializer(SessionInfoDto.serializer()), c) {
            http.get("${c.baseUrl}/Sessions") {
                auth(c.token)
                if (deviceId != null) parameter("deviceId", deviceId)
                parameter("activeWithinSeconds", activeWithinS)
            }
        }
    }

    /**
     * Sends a session a playback command (`Pause`, `Stop`...). Fails with [ApiException.NotFound] on a server without such commands.
     * [takenOver]: this device goes on with what the session plays, which the session's device then tells its user; a server that doesn't know that ignores it.
     */
    suspend fun sendPlaystateCommand(sessionId: String, command: String, takenOver: Boolean = false) {
        val c = creds()
        send(c) {
            http.post("${c.baseUrl}/Sessions/${sessionId.path()}/Playing/${command.path()}") {
                auth(c.token)
                if (takenOver) parameter("takenOver", true)
                timeout { requestTimeoutMillis = reportTimeoutMs }
            }
        }
    }

    /**
     * Holds the server's WebSocket open and gives each of its messages to [onMessage], until the
     * connection ends or fails (it throws then) or nothing came for [silenceMs]: the server answers every
     * keep-alive, so the network has gone without a word. [first] is sent before anything else, and [onOpen] is called once it stands.
     */
    suspend fun listen(
        onOpen: () -> Unit = {},
        keepAliveMs: Long = KEEP_ALIVE_MS,
        silenceMs: Long = keepAliveMs * 5 / 2,
        first: String? = null,
        onMessage: suspend (String) -> Unit,
    ) {
        val c = creds()
        http.webSocket({
            url.takeFrom(c.baseUrl.replaceFirst("http", "ws") + "/socket") // https becomes wss
            parameter("deviceId", clientInfo.deviceId) // how upstream finds the session, with the token
            auth(c.token)
            // Above [silenceMs], which ends a dead connection: an engine that applies it to an open one (Darwin may) must not end a quiet one.
            timeout { socketTimeoutMillis = silenceMs + SOCKET_MARGIN_MS }
        }) {
            if (first != null) outgoing.send(Frame.Text(first))
            onOpen()
            val keepAlive = launch {
                while (true) {
                    delay(keepAliveMs)
                    outgoing.send(Frame.Text(KEEP_ALIVE_MESSAGE))
                }
            }
            try {
                while (true) {
                    val frame = withTimeoutOrNull(silenceMs) { incoming.receiveCatching().getOrNull() } ?: break
                    if (frame is Frame.Text) onMessage(frame.readText())
                }
            } finally {
                keepAlive.cancel()
            }
        }
    }

    /** Ends the session on the server. Best effort: failures are ignored, and it gives up after 5 s. */
    suspend fun logout(session: Credentials? = credentials()) {
        val c = session ?: return
        try {
            send(rejected = null) {
                http.post("${c.baseUrl}/Sessions/Logout") {
                    auth(c.token)
                    timeout { requestTimeoutMillis = logoutTimeoutMs }
                }
            }
        } catch (_: ApiException) {
        }
    }

    private suspend fun report(path: String, report: PlaybackReport, session: Credentials?) {
        val c = session ?: creds()
        send(c) {
            http.post("${c.baseUrl}$path") {
                auth(c.token)
                // Reports wait in line; a server that accepts and then stalls mustn't hold up the rest.
                timeout { requestTimeoutMillis = reportTimeoutMs }
                jsonBody(ApiJson.encodeToString(PlaybackReport.serializer(), report))
            }
        }
    }

    private fun creds(): Credentials = credentials() ?: throw ApiException.Unauthorized()

    private fun HttpRequestBuilder.auth(token: String?) {
        header(HttpHeaders.Authorization, authorizationHeader(clientInfo, token))
    }

    private fun HttpRequestBuilder.jsonBody(json: String) {
        setBody(TextContent(json, ContentType.Application.Json))
    }

    private fun String.path(): String = encodeURLPathPart()

    private suspend fun <T> call(
        deserializer: KSerializer<T>,
        rejected: Credentials? = credentials(),
        request: suspend () -> HttpResponse,
    ): T = withContext(decodeContext) {
        val text = send(rejected, request)
        try {
            ApiJson.decodeFromString(deserializer, text)
        } catch (e: SerializationException) {
            throw ApiException.InvalidResponse(e)
        } catch (e: IllegalArgumentException) {
            throw ApiException.InvalidResponse(e)
        }
    }

    /**
     * Sends the request, maps failures to [ApiException], and returns the body text. [rejected] is
     * the session the request authenticated with, reported to [onUnauthorized] on a 401.
     */
    private suspend fun send(rejected: Credentials?, request: suspend () -> HttpResponse): String {
        val response = try {
            request()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ApiException.Network(e)
        } catch (e: Exception) {
            // Malformed URLs and engine errors: the server can't be reached at that address.
            throw ApiException.Network(e)
        }
        when {
            response.status == HttpStatusCode.Unauthorized -> {
                if (rejected != null) {
                    // A redirect to another host or port drops the token (Ktor's HttpRedirect strips it on a
                    // new authority), so that 401 says nothing about the session. A scheme change alone keeps it.
                    val landed = response.call.request.url
                    val base = try { Url(rejected.baseUrl) } catch (e: Exception) { null }
                    if (base != null && authorityOf(landed) != authorityOf(base)) throw ApiException.ServerMoved(originOf(landed))
                    onUnauthorized(rejected)
                }
                throw ApiException.Unauthorized()
            }
            response.status == HttpStatusCode.NotFound -> throw ApiException.NotFound()
            !response.status.isSuccess() -> throw ApiException.Http(response.status.value)
        }
        return try {
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ApiException.Network(e)
        }
    }

    companion object {
        /** The longest a sign-out's server call may take; the exit wait is sized from it. */
        const val LOGOUT_TIMEOUT_MS = 5_000L

        /** The longest one playback report may take. */
        const val REPORT_TIMEOUT_MS = 3_000L
        /** PlaybackInfo is asked right before playing, so a slow answer isn't worth waiting for: the original file plays then. */
        const val PLAYBACK_INFO_TIMEOUT_MS = 6_000L
        /** A session that plays was heard of in this time: a paused one may be silent for the 15 minutes that rust-impl lists it. */
        private const val SESSION_ACTIVE_S = 16 * 60
        /** Both servers ask for a sign of life every 60 s, and close the connection without one. */
        private const val KEEP_ALIVE_MS = 30_000L
        private const val SOCKET_MARGIN_MS = 15_000L
        private const val KEEP_ALIVE_MESSAGE = """{"MessageType":"KeepAlive"}"""
        private const val BITRATE_TEST_TIMEOUT_MS = 4_000L
        private const val BITRATE_TEST_CHUNK = 64 * 1024
        private const val MAX_POST_REDIRECTS = 5
        /** Episodes per page, with their media sources (a few KB each). */
        private const val EPISODE_PAGE = 100
        private const val AUTHENTICATE_PATH = "/Users/AuthenticateByName"
        private const val RESOLVE_TIMEOUT_MS = 20_000L
    }
}

/**
 * `host[:port]` as Ktor compares it for redirects: the port only when not the scheme's default. A
 * redirect to another authority drops the token, so a 401 from there says nothing about the session.
 */
internal fun authorityOf(url: Url): String =
    url.host.lowercase() + if (url.port != url.protocol.defaultPort) ":${url.port}" else ""

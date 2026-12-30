package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.SessionInfoDto
import dev.jellyfinrust.client.ui.player.FAST_FORWARD_MS
import dev.jellyfinrust.client.ui.player.REWIND_MS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A message on the server's WebSocket. */
@Serializable
private data class ServerMessage(
    @SerialName("MessageType") val type: String = "",
    @SerialName("Data") val data: JsonElement? = null,
)

/** The data of a `Playstate` message: Jellyfin's `PlaystateRequest`. */
@Serializable
private data class PlaystateRequest(
    @SerialName("Command") val command: String = "",
    @SerialName("SeekPositionTicks") val seekPositionTicks: Long? = null,
    /** With a `Stop`: the device that goes on with the playback. Read by hand, so that an odd one doesn't cost the stop. */
    @SerialName("TakenOverBy") val takenOverBy: JsonElement? = null,
)

/**
 * What another device asks this one's player for in a WebSocket message (a `Playstate` message, sent
 * with `POST /Sessions/{id}/Playing/{command}`), in the terms of the system's media controls; null
 * for every other message.
 */
fun playstateCommand(message: String): RemoteCommand? {
    val request = try {
        val parsed = ApiJson.decodeFromString(ServerMessage.serializer(), message)
        if (parsed.type != "Playstate" || parsed.data == null) return null
        ApiJson.decodeFromJsonElement(PlaystateRequest.serializer(), parsed.data)
    } catch (_: IllegalArgumentException) { // a SerializationException is one
        return null
    }
    return when (request.command) {
        "Stop" -> (request.takenOverBy as? JsonObject)?.let { RemoteCommand.TakenOver(TakenOverBy(it.text("DeviceName"), it.text("Client"))) } ?: RemoteCommand.Stop
        "Pause" -> RemoteCommand.Pause
        "Unpause" -> RemoteCommand.Play
        "PlayPause" -> RemoteCommand.TogglePause
        "NextTrack" -> RemoteCommand.Next
        "PreviousTrack" -> RemoteCommand.Previous
        "Seek" -> request.seekPositionTicks?.let { RemoteCommand.SeekTo((it / 10_000).coerceAtLeast(0)) }
        "Rewind" -> RemoteCommand.SeekBy(-REWIND_MS)
        "FastForward" -> RemoteCommand.SeekBy(FAST_FORWARD_MS)
        else -> null
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }

/** Asks for a [sessionsMessage] at once, and after every change but at most one a second. It is sent first: it tells the server that no player is behind the connection. */
const val SESSIONS_START = """{"MessageType":"SessionsStart","Data":"0,1000"}"""

/** The sessions in a WebSocket message (`Sessions`, the answer to [SESSIONS_START]), as `GET /Sessions` lists them; null for every other message. */
fun sessionsMessage(message: String): List<SessionInfoDto>? = try {
    val parsed = ApiJson.decodeFromString(ServerMessage.serializer(), message)
    if (parsed.type != "Sessions" || parsed.data == null) null
    else ApiJson.decodeFromJsonElement(ListSerializer(SessionInfoDto.serializer()), parsed.data)
} catch (_: IllegalArgumentException) {
    null
}

/**
 * What the server's WebSocket brings, for as long as it is collected. [listen] holds one
 * connection until it ends or fails, and says when it stands; it is then made again after a wait that
 * grows from [FIRST_RETRY_MS] to [LAST_RETRY_MS], and starts over once one has stood for [STEADY_MS]: a
 * server that takes connections only to drop them isn't asked every two seconds.
 */
fun <T> fromSocket(listen: suspend (onOpen: () -> Unit, onMessage: suspend (T) -> Unit) -> Unit): Flow<T> = channelFlow {
    var wait = FIRST_RETRY_MS
    while (true) {
        var steady: Job? = null
        try {
            listen({ steady = launch { delay(STEADY_MS); wait = FIRST_RETRY_MS } }, { send(it) })
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive() // a connection that breaks may say so with a cancellation of its own
            // The network is away, or the server has no such connection: nothing depends on it.
        } finally {
            steady?.cancel()
        }
        delay(wait)
        wait = (wait * 2).coerceAtMost(LAST_RETRY_MS)
    }
}

/**
 * Collects [commands] while the player plays and for a while after, and not otherwise: the
 * connection's keep-alives wake a phone's radio, which the stream and the playback reports do anyway
 * while it plays. A paused
 * player listens for as long as the server lists it as playing ([PAUSED_LISTEN_MS]); between two
 * episodes, or two streams of one, the connection stays.
 */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun listenWhilePlaying(status: Flow<PlayerStatus>, commands: Flow<RemoteCommand>, onCommand: suspend (RemoteCommand) -> Unit) {
    status.distinctUntilChanged().transformLatest { s ->
        when (s) {
            PlayerStatus.Playing, PlayerStatus.Buffering, PlayerStatus.Loading -> emit(true)
            else -> {
                delay(if (s == PlayerStatus.Paused) PAUSED_LISTEN_MS else BETWEEN_STREAMS_MS)
                emit(false)
            }
        }
    }.distinctUntilChanged().collectLatest { listening -> if (listening) commands.collect { onCommand(it) } }
}

internal const val FIRST_RETRY_MS = 2_000L
internal const val LAST_RETRY_MS = 30_000L
internal const val STEADY_MS = 60_000L

/** rust-impl lists a paused session as playing for this long after its last report (upstream for 5 minutes). */
internal const val PAUSED_LISTEN_MS = 15 * 60_000L
internal const val BETWEEN_STREAMS_MS = 15_000L

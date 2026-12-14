package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.data.db.KeyValueDao
import dev.jellyfinrust.client.data.db.KeyValueEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The web's subtitle preferences, kept on this device for each server and user (as the web keeps
 * them in localStorage). Playback only reads the stored copy, so starting never waits for the
 * network and a download plays by the same preferences offline. [start] refreshes the copy in the
 * background.
 */
class SubtitlePrefsStore(
    private val dao: KeyValueDao,
    private val fetch: suspend () -> SubtitlePrefs,
) {
    /** The stored preferences of [owner] (server id, user id); the defaults when there are none, or nobody is signed in. */
    suspend fun stored(owner: Pair<String, String>?): SubtitlePrefs {
        val raw = owner?.let { dao.get(key(it)) } ?: return SubtitlePrefs()
        return try {
            ApiJson.decodeFromString(SubtitlePrefs.serializer(), raw)
        } catch (_: Exception) {
            SubtitlePrefs()
        }
    }

    /**
     * Fetches the preferences each time the server is reachable for a signed-in [owner]: at the
     * start, at sign-in and when it comes back. Nothing is asked while offline, and a failed
     * fetch leaves the stored copy as it was.
     */
    fun start(scope: CoroutineScope, owner: StateFlow<Pair<String, String>?>, connection: StateFlow<ConnectionState>) {
        scope.launch {
            combine(owner, connection) { who, state -> who.takeIf { state == ConnectionState.Online } }
                .distinctUntilChanged()
                .collectLatest { who ->
                    if (who == null) return@collectLatest
                    try {
                        dao.put(KeyValueEntity(key(who), ApiJson.encodeToString(SubtitlePrefs.serializer(), fetch())))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The copy already stored stays in use.
                    }
                }
        }
    }

    private fun key(owner: Pair<String, String>) = "subtitlePrefs:${owner.first}:${owner.second}"
}

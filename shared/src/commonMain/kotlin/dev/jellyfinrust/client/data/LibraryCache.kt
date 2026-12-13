package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.CachedResponseDao
import dev.jellyfinrust.client.data.db.CachedResponseEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlin.time.Clock

/**
 * The library as last seen from the server, kept on the device per server and user, so it can be
 * browsed offline. Answers are stored by request; every item a list holds is also stored on its
 * own, so an item seen in a list opens offline without having been opened before.
 */
class LibraryCache(
    private val dao: CachedResponseDao,
    /** The signed-in server and user; nothing is read or kept while signed out. */
    private val owner: () -> Pair<String, String>?,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    suspend fun <T> read(key: String, serializer: KSerializer<T>): T? {
        val (serverId, userId) = owner() ?: return null
        val json = dao.get(serverId, userId, key) ?: return null
        return withContext(Dispatchers.Default) {
            try {
                ApiJson.decodeFromString(serializer, json)
            } catch (_: Exception) {
                null // written by an older version with another shape: as good as missing
            }
        }
    }

    suspend fun <T> write(key: String, serializer: KSerializer<T>, value: T, items: List<BaseItemDto> = emptyList()) {
        val (serverId, userId) = owner() ?: return
        val now = clock()
        val entries = withContext(Dispatchers.Default) {
            listOf(CachedResponseEntity(serverId, userId, key, ApiJson.encodeToString(serializer, value), now)) +
                items.map { CachedResponseEntity(serverId, userId, itemKey(it.id), ApiJson.encodeToString(BaseItemDto.serializer(), it), now) }
        }
        dao.upsertAll(entries)
    }

    companion object {
        fun itemKey(id: String) = "item:$id"
    }
}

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

    suspend fun has(key: String): Boolean {
        val (serverId, userId) = owner() ?: return false
        return dao.has(serverId, userId, key)
    }

    /** Keeps the watch state [items] came with, and the rest of each item as it was kept before. */
    suspend fun writeWatchState(items: List<BaseItemDto>) {
        for (item in items) {
            val kept = read(itemKey(item.id), BaseItemDto.serializer()) ?: item
            write(itemKey(item.id), BaseItemDto.serializer(), kept.copy(userData = item.userData))
        }
    }

    /** [items] of the list kept under [key], with the watch state of those that were kept again since. */
    suspend fun withLaterWatchState(key: String, items: List<BaseItemDto>): List<BaseItemDto> {
        val (serverId, userId) = owner() ?: return items
        val later = dao.newer(serverId, userId, items.map { itemKey(it.id) }, than = key)
        if (later.isEmpty()) return items
        return withContext(Dispatchers.Default) {
            val states = later.mapNotNull { json -> runCatching { ApiJson.decodeFromString(BaseItemDto.serializer(), json) }.getOrNull() }
                .associate { it.id to it.userData }
            items.map { item -> states[item.id]?.let { item.copy(userData = it) } ?: item }
        }
    }

    companion object {
        fun itemKey(id: String) = "item:$id"
    }
}

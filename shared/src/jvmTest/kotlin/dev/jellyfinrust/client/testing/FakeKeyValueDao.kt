package dev.jellyfinrust.client.testing

import dev.jellyfinrust.client.data.db.KeyValueDao
import dev.jellyfinrust.client.data.db.KeyValueEntity

class FakeKeyValueDao : KeyValueDao {
    val values = mutableMapOf<String, String>()
    override suspend fun get(key: String): String? = values[key]
    override suspend fun put(entry: KeyValueEntity) {
        values[entry.key] = entry.value
    }
}

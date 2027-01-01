package dev.jellyfinrust.client.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Query("SELECT * FROM session WHERE id = 0")
    fun observe(): Flow<SessionEntity?>

    @Query("SELECT * FROM session WHERE id = 0")
    suspend fun get(): SessionEntity?

    @Upsert
    suspend fun upsert(session: SessionEntity)

    @Query("DELETE FROM session")
    suspend fun clear()
}

@Dao
interface KeyValueDao {
    @Query("SELECT value FROM key_value WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Upsert
    suspend fun put(entry: KeyValueEntity)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download WHERE serverId = :serverId AND userId = :userId ORDER BY sortKey, createdAt")
    fun observeForUser(serverId: String, userId: String): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM download WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    fun observe(serverId: String, userId: String, itemId: String): Flow<DownloadEntity?>

    @Query("SELECT * FROM download WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    suspend fun get(serverId: String, userId: String, itemId: String): DownloadEntity?

    @Query(
        "SELECT * FROM download WHERE state = 'Queued' AND serverId = :serverId AND userId = :userId " +
            "ORDER BY createdAt, sortKey LIMIT 1",
    )
    suspend fun nextQueued(serverId: String, userId: String): DownloadEntity?

    /** The first [limit] queued rows, in the order [nextQueued] takes them. */
    @Query(
        "SELECT * FROM download WHERE state = 'Queued' AND serverId = :serverId AND userId = :userId " +
            "ORDER BY createdAt, sortKey LIMIT :limit",
    )
    suspend fun queued(serverId: String, userId: String, limit: Int): List<DownloadEntity>

    /** The running and the queued rows. */
    @Query(
        "SELECT itemId, kind, title, sortKey, expectedBytes, downloadedBytes, state, error, createdAt, " +
            "(SELECT c.title FROM offline_container c WHERE c.serverId = d.serverId AND c.userId = d.userId AND c.itemId = d.seriesId) AS series " +
            "FROM download d WHERE serverId = :serverId AND userId = :userId AND state IN ('Downloading', 'Queued')",
    )
    fun observeActive(serverId: String, userId: String): Flow<List<ActiveDownload>>

    @Upsert
    suspend fun upsert(download: DownloadEntity)

    @Query("UPDATE download SET downloadedBytes = :bytes WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    suspend fun updateProgress(serverId: String, userId: String, itemId: String, bytes: Long)

    @Query("UPDATE download SET metadataJson = :json WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    suspend fun updateMetadata(serverId: String, userId: String, itemId: String, json: String)

    @Query(
        "UPDATE download SET state = :state, error = :error " +
            "WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId",
    )
    suspend fun updateState(serverId: String, userId: String, itemId: String, state: DownloadState, error: String?)

    @Query("DELETE FROM download WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    suspend fun delete(serverId: String, userId: String, itemId: String)

    @Query("UPDATE download SET state = 'Queued' WHERE state = 'Downloading'")
    suspend fun resetDownloading()

    /** Finished downloads of every user, to check their files at startup. */
    @Query("SELECT * FROM download WHERE state = 'Done'")
    suspend fun allDone(): List<DownloadEntity>

    @Query("SELECT * FROM download WHERE serverId = :serverId AND userId = :userId AND seriesId = :seriesId ORDER BY sortKey")
    suspend fun forSeries(serverId: String, userId: String, seriesId: String): List<DownloadEntity>

    @Query("SELECT * FROM download WHERE serverId = :serverId AND userId = :userId AND seasonId = :seasonId ORDER BY sortKey")
    suspend fun forSeason(serverId: String, userId: String, seasonId: String): List<DownloadEntity>
}

@Dao
interface OfflineContainerDao {
    @Query("SELECT * FROM offline_container WHERE serverId = :serverId AND userId = :userId ORDER BY sortKey, title")
    fun observeForUser(serverId: String, userId: String): Flow<List<OfflineContainerEntity>>

    @Query("SELECT * FROM offline_container WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    suspend fun get(serverId: String, userId: String, itemId: String): OfflineContainerEntity?

    @Upsert
    suspend fun upsert(container: OfflineContainerEntity)

    @Query("DELETE FROM offline_container WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    suspend fun delete(serverId: String, userId: String, itemId: String)

    /** The series row and its season rows. */
    @Query(
        "SELECT * FROM offline_container WHERE serverId = :serverId AND userId = :userId " +
            "AND (itemId = :seriesId OR seriesId = :seriesId)",
    )
    suspend fun forSeries(serverId: String, userId: String, seriesId: String): List<OfflineContainerEntity>
}

@Dao
interface PlaybackPositionDao {
    @Query("SELECT * FROM playback_position WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId")
    suspend fun get(serverId: String, userId: String, itemId: String): PlaybackPositionEntity?

    @Upsert
    suspend fun upsert(position: PlaybackPositionEntity)

    @Query("SELECT * FROM playback_position WHERE serverId = :serverId AND userId = :userId AND synced = 0")
    suspend fun unsynced(serverId: String, userId: String): List<PlaybackPositionEntity>

    /** Marks the row synced only if nothing changed it since [updatedAt]. */
    @Query(
        "UPDATE playback_position SET synced = 1 " +
            "WHERE serverId = :serverId AND userId = :userId AND itemId = :itemId AND updatedAt = :updatedAt",
    )
    suspend fun markSynced(serverId: String, userId: String, itemId: String, updatedAt: Long)
}

@Dao
interface CachedResponseDao {
    @Query("SELECT json FROM cached_response WHERE serverId = :serverId AND userId = :userId AND `key` = :key")
    suspend fun get(serverId: String, userId: String, key: String): String?

    @Query("SELECT EXISTS(SELECT 1 FROM cached_response WHERE serverId = :serverId AND userId = :userId AND `key` = :key)")
    suspend fun has(serverId: String, userId: String, key: String): Boolean

    /** Those of [keys] kept later than [than] was. */
    @Query(
        "SELECT json FROM cached_response WHERE serverId = :serverId AND userId = :userId AND `key` IN (:keys) AND updatedAt > " +
            "(SELECT updatedAt FROM cached_response WHERE serverId = :serverId AND userId = :userId AND `key` = :than)",
    )
    suspend fun newer(serverId: String, userId: String, keys: List<String>, than: String): List<String>

    @Upsert
    suspend fun upsertAll(entries: List<CachedResponseEntity>)
}

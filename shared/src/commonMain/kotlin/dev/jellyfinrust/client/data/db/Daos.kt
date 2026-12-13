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

    @Query("SELECT * FROM download WHERE itemId = :itemId")
    fun observe(itemId: String): Flow<DownloadEntity?>

    @Query("SELECT * FROM download WHERE itemId = :itemId")
    suspend fun get(itemId: String): DownloadEntity?

    @Query(
        "SELECT * FROM download WHERE state = 'Queued' AND serverId = :serverId AND userId = :userId " +
            "ORDER BY createdAt, sortKey LIMIT 1",
    )
    suspend fun nextQueued(serverId: String, userId: String): DownloadEntity?

    @Upsert
    suspend fun upsert(download: DownloadEntity)

    @Query("UPDATE download SET downloadedBytes = :bytes WHERE itemId = :itemId")
    suspend fun updateProgress(itemId: String, bytes: Long)

    @Query("UPDATE download SET state = :state, error = :error WHERE itemId = :itemId")
    suspend fun updateState(itemId: String, state: DownloadState, error: String?)

    @Query("DELETE FROM download WHERE itemId = :itemId")
    suspend fun delete(itemId: String)

    @Query("UPDATE download SET state = 'Queued' WHERE state = 'Downloading'")
    suspend fun resetDownloading()

    @Query("SELECT * FROM download WHERE seriesId = :seriesId ORDER BY sortKey")
    suspend fun forSeries(seriesId: String): List<DownloadEntity>

    @Query("SELECT * FROM download WHERE seasonId = :seasonId ORDER BY sortKey")
    suspend fun forSeason(seasonId: String): List<DownloadEntity>
}

@Dao
interface OfflineContainerDao {
    @Query("SELECT * FROM offline_container WHERE serverId = :serverId AND userId = :userId ORDER BY sortKey, title")
    fun observeForUser(serverId: String, userId: String): Flow<List<OfflineContainerEntity>>

    @Query("SELECT * FROM offline_container WHERE itemId = :itemId")
    suspend fun get(itemId: String): OfflineContainerEntity?

    @Upsert
    suspend fun upsert(container: OfflineContainerEntity)

    @Query("DELETE FROM offline_container WHERE itemId = :itemId")
    suspend fun delete(itemId: String)
}

@Dao
interface PlaybackPositionDao {
    @Query("SELECT * FROM playback_position WHERE itemId = :itemId")
    suspend fun get(itemId: String): PlaybackPositionEntity?

    @Upsert
    suspend fun upsert(position: PlaybackPositionEntity)

    @Query("SELECT * FROM playback_position WHERE synced = 0")
    suspend fun unsynced(): List<PlaybackPositionEntity>

    /** Marks the row synced only if nothing changed it since [updatedAt]. */
    @Query("UPDATE playback_position SET synced = 1 WHERE itemId = :itemId AND updatedAt = :updatedAt")
    suspend fun markSynced(itemId: String, updatedAt: Long)
}

package dev.jellyfinrust.client.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "session")
data class SessionEntity(
    @PrimaryKey val id: Int = 0,
    val serverUrl: String,
    val serverId: String,
    val userId: String,
    val userName: String,
    val token: String,
)

@Entity(tableName = "key_value")
data class KeyValueEntity(
    @PrimaryKey val key: String,
    val value: String,
)

enum class DownloadState { Queued, Downloading, Paused, Done, Failed }

@Entity(tableName = "download")
data class DownloadEntity(
    @PrimaryKey val itemId: String,
    val serverId: String,
    val userId: String,
    /** `Movie` or `Episode`. */
    val kind: String,
    val seriesId: String?,
    val seasonId: String?,
    val title: String,
    /** Orders episodes: season number × 10 000 + episode number. */
    val sortKey: Long,
    /** The stored item (see the download manager) as JSON. */
    val metadataJson: String,
    val mediaSourceId: String?,
    val container: String,
    val expectedBytes: Long,
    val downloadedBytes: Long,
    val state: DownloadState,
    val error: String?,
    val createdAt: Long,
)

@Entity(tableName = "offline_container")
data class OfflineContainerEntity(
    @PrimaryKey val itemId: String,
    val serverId: String,
    val userId: String,
    /** `Series` or `Season`. */
    val kind: String,
    val seriesId: String?,
    val title: String,
    val sortKey: Long,
    val metadataJson: String,
    val createdAt: Long,
)

@Entity(tableName = "playback_position")
data class PlaybackPositionEntity(
    @PrimaryKey val itemId: String,
    val positionTicks: Long,
    val played: Boolean,
    /** Epoch milliseconds of the last local change. */
    val updatedAt: Long,
    val synced: Boolean,
)

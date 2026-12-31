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

@Entity(tableName = "download", primaryKeys = ["serverId", "userId", "itemId"])
data class DownloadEntity(
    val itemId: String,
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

/** What a notification needs of a running or queued [DownloadEntity], which is read at every progress: not its metadata. */
data class ActiveDownload(
    val itemId: String,
    val kind: String,
    val title: String,
    /** The show's name, from its own row. */
    val series: String?,
    val sortKey: Long,
    val expectedBytes: Long,
    val downloadedBytes: Long,
    val state: DownloadState,
    val error: String?,
    val createdAt: Long,
)

@Entity(tableName = "offline_container", primaryKeys = ["serverId", "userId", "itemId"])
data class OfflineContainerEntity(
    val itemId: String,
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

@Entity(tableName = "playback_position", primaryKeys = ["serverId", "userId", "itemId"])
data class PlaybackPositionEntity(
    val serverId: String,
    val userId: String,
    val itemId: String,
    val positionTicks: Long,
    val played: Boolean,
    /** Epoch milliseconds of the last local change. */
    val updatedAt: Long,
    val synced: Boolean,
)

/** A server answer kept so the library can be browsed offline (see LibraryCache), as JSON. */
@Entity(tableName = "cached_response", primaryKeys = ["serverId", "userId", "key"])
data class CachedResponseEntity(
    val serverId: String,
    val userId: String,
    val key: String,
    val json: String,
    /** Epoch milliseconds of when it was fetched. */
    val updatedAt: Long,
)

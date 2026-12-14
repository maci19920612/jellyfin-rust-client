package dev.jellyfinrust.client.testing

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState

val testSession = Session("http://h", "srv1", "u1", "admin", "tok")

fun movie(id: String, name: String = "Movie $id", year: Int? = 2020, positionTicks: Long = 0, runtime: Long? = 600_000_000) =
    BaseItemDto(
        id = id, name = name, type = "Movie", productionYear = year, runTimeTicks = runtime,
        imageTags = mapOf("Primary" to "tag-$id"), userData = UserItemDataDto(playbackPositionTicks = positionTicks),
    )

fun series(id: String, name: String = "Series $id") =
    BaseItemDto(id = id, name = name, type = "Series", imageTags = mapOf("Primary" to "tag-$id"))

fun episode(
    id: String, seriesId: String = "s1", season: Int = 1, number: Int = 1, name: String = "Episode $id",
    positionTicks: Long = 0, played: Boolean = false,
) =
    BaseItemDto(
        id = id, name = name, type = "Episode", seriesId = seriesId, seriesName = "Series $seriesId",
        seasonId = "season-$season", parentIndexNumber = season, indexNumber = number,
        imageTags = mapOf("Primary" to "thumb-$id"), seriesPrimaryImageTag = "tag-$seriesId", runTimeTicks = 200_000_000,
        userData = UserItemDataDto(playbackPositionTicks = positionTicks, played = played),
    )

fun library(id: String, name: String, collectionType: String?) =
    BaseItemDto(id = id, name = name, type = "CollectionFolder", collectionType = collectionType)

/** A download row for UI and model tests. */
fun downloadRow(
    id: String,
    state: DownloadState,
    done: Long = 0,
    total: Long = 1_000,
    error: String? = null,
    kind: String = "Movie",
    seriesId: String? = null,
    seasonId: String? = null,
    title: String = "Item $id",
    sortKey: Long = 0,
    createdAt: Long = 0,
) = DownloadEntity(
    itemId = id, serverId = "srv1", userId = "u1", kind = kind, seriesId = seriesId, seasonId = seasonId, title = title,
    sortKey = sortKey, metadataJson = "{}", mediaSourceId = id, container = "mkv", expectedBytes = total,
    downloadedBytes = done, state = state, error = error, createdAt = createdAt,
)

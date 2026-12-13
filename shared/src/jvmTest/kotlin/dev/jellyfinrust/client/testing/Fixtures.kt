package dev.jellyfinrust.client.testing

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.Session

val testSession = Session("http://h", "srv1", "u1", "admin", "tok")

fun movie(id: String, name: String = "Movie $id", year: Int? = 2020, positionTicks: Long = 0, runtime: Long? = 600_000_000) =
    BaseItemDto(
        id = id, name = name, type = "Movie", productionYear = year, runTimeTicks = runtime,
        imageTags = mapOf("Primary" to "tag-$id"), userData = UserItemDataDto(playbackPositionTicks = positionTicks),
    )

fun series(id: String, name: String = "Series $id") =
    BaseItemDto(id = id, name = name, type = "Series", imageTags = mapOf("Primary" to "tag-$id"))

fun episode(id: String, seriesId: String = "s1", season: Int = 1, number: Int = 1, name: String = "Episode $id") =
    BaseItemDto(
        id = id, name = name, type = "Episode", seriesId = seriesId, seriesName = "Series $seriesId",
        seasonId = "season-$season", parentIndexNumber = season, indexNumber = number,
        imageTags = mapOf("Primary" to "thumb-$id"), seriesPrimaryImageTag = "tag-$seriesId", runTimeTicks = 200_000_000,
    )

fun library(id: String, name: String, collectionType: String?) =
    BaseItemDto(id = id, name = name, type = "CollectionFolder", collectionType = collectionType)

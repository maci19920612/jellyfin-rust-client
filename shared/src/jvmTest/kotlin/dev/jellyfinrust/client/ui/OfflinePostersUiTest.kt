package dev.jellyfinrust.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.storage.Owner
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.testing.RangeServer
import dev.jellyfinrust.client.ui.navigation.Route
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, coil3.annotation.DelicateCoilApi::class)
class OfflinePostersUiTest {
    private val server = MockServer().apply {
        publicInfo()
        auth()
    }
    private val graph = runBlocking {
        AppGraph.create(FakePlatformServices(), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
    }

    @AfterTest
    fun resetLoader() = SingletonImageLoader.reset()

    private fun solidJpeg(rgb: Int, width: Int = 30, height: Int = 45): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) img.setRGB(x, y, rgb)
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(img, "jpg", out)
            out.toByteArray()
        }
    }

    private fun isReddish(c: Color): Boolean = c.red > 0.7f && c.green < 0.3f && c.blue < 0.3f
    private fun isBluish(c: Color): Boolean = c.blue > 0.7f && c.red < 0.3f && c.green < 0.45f

    private fun sampleColor(pixels: androidx.compose.ui.graphics.PixelMap, x: Int = 10, y: Int = 10): Color =
        pixels[x.coerceIn(0, pixels.width - 1), y.coerceIn(0, pixels.height - 1)]

    private fun writeSavedPoster(itemId: String, rgb: Int, width: Int = 30, height: Int = 45) {
        val file = File(graph.platform.dirs.imageFile(Owner("srv1", "u1"), itemId).toString())
        file.parentFile.mkdirs()
        file.writeBytes(solidJpeg(rgb, width, height))
    }

    private fun serveCatalogWithMedia() {
        val bytes = ByteArray(1_000)
        val range = RangeServer(bytes)
        val movie = BaseItemDto(
            id = "m1", name = "Alpha Movie", type = "Movie",
            imageTags = mapOf("Primary" to "tag-m1"),
            locationType = "FileSystem",
            mediaSources = listOf(MediaSourceInfo("m1", "mkv", bytes.size.toLong())),
        )
        val otherMovie = BaseItemDto(id = "m2", name = "Beta Movie", type = "Movie", imageTags = mapOf("Primary" to "tag-m2"))
        val series = BaseItemDto(id = "s1", name = "Gamma Show", type = "Series", imageTags = mapOf("Primary" to "tag-s1"))
        val season = BaseItemDto(id = "se1", name = "Season 1", type = "Season", seriesId = "s1", indexNumber = 1, imageTags = mapOf("Primary" to "tag-se1"))
        val episode = BaseItemDto(
            id = "e1", name = "Pilot", type = "Episode", seriesId = "s1", seriesName = "Gamma Show",
            seasonId = "se1", seasonName = "Season 1", parentIndexNumber = 1, indexNumber = 1,
            imageTags = mapOf("Primary" to "tag-e1"),
            seriesPrimaryImageTag = "tag-s1",
            locationType = "FileSystem",
            mediaSources = listOf(MediaSourceInfo("e1", "mkv", bytes.size.toLong())),
        )
        val moviesLib = BaseItemDto(id = "lib-m", name = "Movies", type = "CollectionFolder", collectionType = "movies")
        val showsLib = BaseItemDto(id = "lib-s", name = "Shows", type = "CollectionFolder", collectionType = "tvshows")

        server.json("/UserViews", ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(listOf(moviesLib, showsLib), 2, 0)))
        server.json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
        server.json("/Shows/NextUp", """{"Items":[],"TotalRecordCount":0}""")
        server.on("/Users/u1/Items/Latest") {
            val parent = it.url.parameters["ParentId"]
            val list = if (parent == "lib-m") listOf(movie, otherMovie) else listOf(series)
            respond(
                ApiJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(BaseItemDto.serializer()), list),
                HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        server.on("/Users/u1/Items") {
            val parent = it.url.parameters["ParentId"]
            val result = if (parent == "lib-m") ItemsResult(listOf(movie, otherMovie), 2, 0) else ItemsResult(listOf(series), 1, 0)
            respond(ApiJson.encodeToString(ItemsResult.serializer(), result), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        server.json("/Users/u1/Items/m1", ApiJson.encodeToString(BaseItemDto.serializer(), movie))
        server.json("/Users/u1/Items/s1", ApiJson.encodeToString(BaseItemDto.serializer(), series))
        server.json("/Users/u1/Items/se1", ApiJson.encodeToString(BaseItemDto.serializer(), season))
        server.json("/Users/u1/Items/e1", ApiJson.encodeToString(BaseItemDto.serializer(), episode))
        server.json("/Shows/s1/Seasons", ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(listOf(season), 1, 0)))
        server.json("/Shows/s1/Episodes", ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(listOf(episode), 1, 0)))
        server.on("/Videos/m1/stream") { range.handle(this, it) }
        server.on("/Videos/e1/stream") { range.handle(this, it) }
    }

    @Test
    fun offlineDownloadedMovieAndSeriesShowSavedPostersOnHomeLibraryAndSeriesDetails() = runComposeUiTest {
        serveCatalogWithMedia()
        val red = 0xDC143C // saved download poster color
        // For the downloads' own posters; no screen loads an image before the server is gone.
        server.on("/Items/m1/Images/Primary") { respond(solidJpeg(red), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg")) }
        server.on("/Items/s1/Images/Primary") { respond(solidJpeg(red), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg")) }
        server.on("/Items/se1/Images/Primary") { respond(solidJpeg(red), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg")) }
        server.on("/Items/e1/Images/Primary") { respond(solidJpeg(red, width = 48, height = 27), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg")) }

        runBlocking {
            graph.start()
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            graph.downloadManager.requestItem("m1")
            graph.downloadManager.requestItem("e1")
            // Warm the metadata cache (as background sync does), WITHOUT loading images in Coil.
            graph.libraryRepository.home()
            graph.libraryRepository.page("lib-m", "movies", 0, 50)
            graph.libraryRepository.page("lib-s", "tvshows", 0, 50)
            graph.libraryRepository.item("s1")
            graph.libraryRepository.seasons("s1")
            graph.libraryRepository.episodePage("s1", "se1", 0, 100)
        }
        waitUntil(timeoutMillis = 10_000) {
            runBlocking { graph.downloadManager.localMedia("m1") != null && graph.downloadManager.localMedia("e1") != null }
        }
        // Ensure saved posters exist on disk.
        writeSavedPoster("m1", red)
        writeSavedPoster("s1", red)
        writeSavedPoster("se1", red)
        writeSavedPoster("e1", red, width = 48, height = 27)

        // Go offline before any image is ever loaded by Coil.
        server.on("/System/Info/Public") { throw java.io.IOException("offline") }
        server.on("/Items/m1/Images/Primary") { throw java.io.IOException("offline") }
        server.on("/Items/m2/Images/Primary") { throw java.io.IOException("offline") }
        server.on("/Items/s1/Images/Primary") { throw java.io.IOException("offline") }
        server.on("/Items/se1/Images/Primary") { throw java.io.IOException("offline") }
        server.on("/Items/e1/Images/Primary") { throw java.io.IOException("offline") }
        graph.connectivity.reportFailure()
        waitUntil(timeoutMillis = 10_000) { graph.connectivity.state.value == ConnectionState.Offline }

        setContent { Box(Modifier.size(1000.dp, 900.dp)) { App(graph) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("home.list")).fetchSemanticsNodes().isNotEmpty() }

        // 1. Home screen: downloaded movie shows saved poster (red).
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(1)
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("poster.Alpha Movie")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { isReddish(sampleColor(onNodeWithTag("poster.Alpha Movie").captureToImage().toPixelMap())) }
        // Non-downloaded movie offline with no cache stays on initial fallback (not red).
        assertFalse(isReddish(sampleColor(onNodeWithTag("poster.Beta Movie").captureToImage().toPixelMap())))

        // Home screen: downloaded series shows saved poster (red).
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(2)
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("poster.Gamma Show")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { isReddish(sampleColor(onNodeWithTag("poster.Gamma Show").captureToImage().toPixelMap())) }

        // 2. Movies library list: downloaded movie shows saved poster, non-downloaded does not.
        runOnIdle { graph.navigator.resetTo(Route.Library("lib-m", "Movies", "movies")) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("poster.Alpha Movie")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { isReddish(sampleColor(onNodeWithTag("poster.Alpha Movie").captureToImage().toPixelMap())) }
        assertFalse(isReddish(sampleColor(onNodeWithTag("poster.Beta Movie").captureToImage().toPixelMap())))

        // 3. Shows library list: downloaded series shows saved poster.
        runOnIdle { graph.navigator.resetTo(Route.Library("lib-s", "Shows", "tvshows")) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("poster.Gamma Show")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { isReddish(sampleColor(onNodeWithTag("poster.Gamma Show").captureToImage().toPixelMap())) }

        // 4. Series details screen: series header poster and season episode still show saved images.
        runOnIdle { graph.navigator.push(Route.Series("s1")) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("episode.e1")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) {
            isReddish(sampleColor(onNodeWithTag("screen.series").captureToImage().toPixelMap(), x = 50, y = 50))
        }
        waitUntil(timeoutMillis = 10_000) {
            isReddish(sampleColor(onNodeWithTag("episode.e1").captureToImage().toPixelMap(), x = 40, y = 40))
        }
    }

    @Test
    fun onlineDownloadedMovieStillLoadsSizedNetworkImage() = runComposeUiTest {
        serveCatalogWithMedia()
        val red = 0xDC143C // saved download poster color
        val blue = 0x1450DC // online server image color
        val requested = CopyOnWriteArrayList<Parameters>()
        server.on("/Items/m1/Images/Primary") {
            requested += it.url.parameters
            respond(solidJpeg(blue), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
        }

        runBlocking {
            graph.start()
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            graph.downloadManager.requestItem("m1")
            graph.libraryRepository.page("lib-m", "movies", 0, 50)
        }
        waitUntil(timeoutMillis = 10_000) { runBlocking { graph.downloadManager.localMedia("m1") != null } }
        writeSavedPoster("m1", red)
        assertEquals(ConnectionState.Online, graph.connectivity.state.value)

        setContent { Box(Modifier.size(1000.dp, 900.dp)) { App(graph) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.resetTo(Route.Library("lib-m", "Movies", "movies")) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("poster.Alpha Movie")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { isBluish(sampleColor(onNodeWithTag("poster.Alpha Movie").captureToImage().toPixelMap())) }
        assertTrue(requested.any { it["fillWidth"] != null && it["fillHeight"] != null }, "expected sized image request: $requested")
    }
}

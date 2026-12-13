package dev.jellyfinrust.client.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.testing.RangeServer
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.MockServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import dev.jellyfinrust.client.ui.navigation.Route
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AppUiTest {
    private val server = MockServer().apply {
        publicInfo(); auth()
        json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
    }
    private val graph = runBlocking {
        AppGraph.create(FakePlatformServices(), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
    }

    @Test
    fun noSessionShowsLogin() = runComposeUiTest {
        setContent { App(graph) }
        onNodeWithTag("login.submit").assertExists()
    }

    @Test
    fun sessionShowsHomeWithSidebar() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("sidebar").assertExists()
    }

    @Test
    fun openMovieAndGoBack() = runComposeUiTest {
        server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/Latest", """[{"Id":"m1","Name":"Test Movie","Type":"Movie"}]""")
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","Overview":"A test."}""")
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("poster.Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("poster.Test Movie").performClick()
        waitUntil { onAllNodes(hasText("A test.")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.back").performClick()
        waitUntil { onAllNodes(hasTestTag("poster.Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.back").assertDoesNotExist()
    }

    @Test
    fun playerCanBeLeftWithBack() = runComposeUiTest {
        server.json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("e1")) }
        waitUntil { onAllNodes(hasTestTag("screen.player")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.back").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun downloadsOpensFromTheSidebar() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("nav.downloads")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.downloads").performClick()
        waitUntil { onAllNodes(hasText("Nothing downloaded yet. Use Download on a movie or series.")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun downloadAMovieFromItsDetails() = runComposeUiTest {
        val bytes = ByteArray(100_000) { it.toByte() }
        val movie = BaseItemDto(
            id = "m1", name = "Test Movie", type = "Movie", overview = "A test.",
            mediaSources = listOf(MediaSourceInfo("m1", "mkv", bytes.size.toLong())),
        )
        server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/Latest", """[{"Id":"m1","Name":"Test Movie","Type":"Movie"}]""")
        server.json("/Users/u1/Items/m1", ApiJson.encodeToString(BaseItemDto.serializer(), movie))
        val range = RangeServer(bytes)
        server.on("/Videos/m1/stream") { range.handle(this, it) }
        runBlocking {
            graph.start()
            graph.sessionRepository.signIn("http://h", "admin", "admin")
        }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("poster.Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("poster.Test Movie").performClick()
        waitUntil { onAllNodes(hasTestTag("download.m1.start")).fetchSemanticsNodes().isNotEmpty() }

        onNodeWithTag("download.m1.start").performClick()

        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Downloaded")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.downloads").performClick()
        waitUntil { onAllNodes(hasTestTag("downloads.movie.m1")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Test Movie").assertExists()
    }

    @Test
    fun sessionClearedReturnsToLogin() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runBlocking { graph.sessionRepository.onUnauthorized("tok") }
        waitUntil { onAllNodes(hasTestTag("login.submit")).fetchSemanticsNodes().isNotEmpty() }
    }
}

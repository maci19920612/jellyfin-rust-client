package dev.jellyfinrust.client.ui

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.down
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.up
import androidx.compose.ui.test.performTouchInput
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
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
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.PulledPastTheEnd
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.ui.player.awaitPlaybackReports
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import dev.jellyfinrust.client.testing.MockServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

    /** The singleton loader outlives a test, and would fetch through its server in the next one. */
    @AfterTest
    fun resetLoader() = coil3.SingletonImageLoader.reset()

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
    fun onAPhoneTheSidebarHidesBehindAHamburgerThatNavigates() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { Box(Modifier.size(400.dp, 800.dp)) { App(graph) } }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("nav.menu").performClick()
        waitUntil { onAllNodes(hasTestTag("nav.downloads")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.downloads").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.downloads")).fetchSemanticsNodes().isNotEmpty() }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist() // the drawer closed
        onNodeWithTag("nav.menu").assertExists()
    }

    @Test
    fun onAPhoneTheHamburgerIsOnlyOnTheTopLevelScreens() = runComposeUiTest {
        server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/Latest", """[{"Id":"m1","Name":"Test Movie","Type":"Movie"}]""")
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","Overview":"A test."}""")
        server.json("/Users/u1/Items", """{"Items":[{"Id":"m1","Name":"Test Movie","Type":"Movie"}],"TotalRecordCount":1}""")
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { Box(Modifier.size(400.dp, 800.dp)) { App(graph) } }
        waitUntil { onAllNodes(hasTestTag("poster.Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        // Home: the hamburger, no back arrow.
        onNodeWithTag("nav.menu").assertExists()
        onNodeWithTag("nav.back").assertDoesNotExist()
        // A library grid: the same.
        runOnIdle { graph.navigator.resetTo(Route.Library("l1", "Movies", "movies")) }
        waitUntil { onAllNodes(hasTestTag("screen.library")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.menu").assertExists()
        onNodeWithTag("nav.back").assertDoesNotExist()
        // A movie below it: the back arrow only, and a swipe from the edge opens nothing.
        runOnIdle { graph.navigator.push(Route.Movie("m1")) }
        waitUntil { onAllNodes(hasText("A test.")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.back").assertExists()
        onNodeWithTag("nav.menu").assertDoesNotExist()
        onNodeWithTag("screen.movie").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(2f, 300f))
            moveTo(androidx.compose.ui.geometry.Offset(100f, 300f))
            moveTo(androidx.compose.ui.geometry.Offset(250f, 300f))
            up()
        }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
        // Series details are below the top level as well.
        runOnIdle { graph.navigator.push(Route.Series("s1")) }
        waitUntil { onAllNodes(hasTestTag("nav.back")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.menu").assertDoesNotExist()
        runOnIdle { graph.navigator.pop() }
        // Back to the movie, then to the library: the hamburger returns.
        onNodeWithTag("nav.back").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.library")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.menu").assertExists()
        onNodeWithTag("nav.back").assertDoesNotExist()
    }

    @Test
    fun onAPhoneChoosingALibraryFromTheDrawerClosesItAndOpensTheGrid() = runComposeUiTest {
        server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/Latest", """[{"Id":"m1","Name":"Test Movie","Type":"Movie"}]""")
        server.json("/Users/u1/Items", """{"Items":[{"Id":"m1","Name":"Test Movie","Type":"Movie"}],"TotalRecordCount":1}""")
        graph.sidebarLibraries.start(CoroutineScope(SupervisorJob() + Dispatchers.Default)) // the graph's own start() is not run in tests
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { Box(Modifier.size(400.dp, 800.dp)) { App(graph) } }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.menu").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag("nav.library.Movies")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.library.Movies").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.library")).fetchSemanticsNodes().isNotEmpty() }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("nav.menu").assertExists()
    }

    @Test
    fun onAPhoneChoosingDownloadsAndHomeFromTheDrawerClosesIt() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { Box(Modifier.size(400.dp, 800.dp)) { App(graph) } }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.menu").performClick()
        waitUntil { onAllNodes(hasTestTag("nav.downloads")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.downloads").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.downloads")).fetchSemanticsNodes().isNotEmpty() }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("nav.menu").performClick()
        waitUntil { onAllNodes(hasTestTag("nav.home")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.home").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
    }

    @Test
    fun crossingTheBreakpointDoesNotReloadHome() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        val width = androidx.compose.runtime.mutableStateOf(400)
        setContent { Box(Modifier.size(width.value.dp, 800.dp)) { App(graph) } }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        fun resumeRequests() = server.requests.count { it.url.encodedPath == "/Users/u1/Items/Resume" }
        val before = resumeRequests()
        width.value = 900
        waitUntil { onAllNodes(hasTestTag("sidebar")).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        width.value = 400
        waitUntil { onAllNodes(hasTestTag("nav.menu")).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        assertEquals(before, resumeRequests(), "the home screen was reloaded")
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
    fun playerIsLeftWithItsOwnCloseButton() = runComposeUiTest {
        server.json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("e1")) }
        waitUntil { onAllNodes(hasTestTag("screen.player")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.back").assertDoesNotExist() // the player has its own way out
        onNodeWithTag("player.close").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun systemBackLeavesThePlayerTheWayItsCloseButtonDoes() = runComposeUiTest {
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie"}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val graph = runBlocking {
            AppGraph.create(FakePlatformServices(player = player), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
        }
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitUntil { player.opened != null }
        runBlocking { graph.awaitPlaybackReports() }
        runOnIdle { assertTrue(graph.navigator.systemBack()) } // Android's Back
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runBlocking { graph.awaitPlaybackReports() }
        assertEquals(
            listOf("/Sessions/Playing", "/Sessions/Playing/Stopped"),
            server.requests.map { it.url.encodedPath }.filter { it.startsWith("/Sessions/Playing") },
        )
        waitUntil { player.released }
    }

    @Test
    fun aMovieThatEndsShowsTheScreenItWasOpenedFromWithItsNewWatchedState() = runComposeUiTest {
        // The server knows that the movie is watched once it has the stop report, which takes it a moment.
        val watched = java.util.concurrent.atomic.AtomicBoolean(false)
        server.on("/Users/u1/Items/m1") {
            val userData = if (watched.get()) """{"Played":true,"PlaybackPositionTicks":0}""" else """{"Played":false,"PlaybackPositionTicks":300000000}"""
            respond(
                """{"Id":"m1","Name":"Test Movie","Type":"Movie","RunTimeTicks":600000000,"UserData":$userData}""",
                HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"),
            )
        }
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { delay(500); watched.set(true); respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val graph = runBlocking {
            AppGraph.create(FakePlatformServices(player = player), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
        }
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Movie("m1")) }
        waitUntil { onAllNodes(hasText("Resume", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitUntil { player.opened != null }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 59_000, durationMs = 60_000)
        waitForIdle()
        onNodeWithTag("screen.player").assertExists()
        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag("screen.player")).fetchSemanticsNodes().isEmpty() }
        assertEquals(Route.Movie("m1"), graph.navigator.current.route)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText("Resume", substring = true)).fetchSemanticsNodes().isEmpty() }
        val paths = server.requests.map { it.url.encodedPath }
        assertEquals(1, paths.count { it == "/Sessions/Playing/Stopped" })
        assertTrue(paths.lastIndexOf("/Users/u1/Items/m1") > paths.indexOf("/Sessions/Playing/Stopped"), paths.toString())
        waitUntil { player.released }
    }

    @Test
    fun aLibraryTileOnHomeIsCoveredByItsNewestItemsPoster() = runComposeUiTest {
        // rust-impl lists no image for a library: the tile asks for the newest item's poster, 16:9.
        server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/Latest", """[{"Id":"m1","Name":"Test Movie","Type":"Movie"}]""")
        val imageRequests = java.util.concurrent.CopyOnWriteArrayList<io.ktor.http.Parameters>()
        server.on("/Items/m1/Images/Primary") { imageRequests += it.url.parameters; respond("", HttpStatusCode.NotFound) }
        val graph = runBlocking {
            AppGraph.create(FakePlatformServices(), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
        }
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        // An earlier test's loader would fetch through its own server: this test's loads go through the graph's.
        coil3.SingletonImageLoader.setUnsafe(dev.jellyfinrust.client.ui.images.buildImageLoader(coil3.PlatformContext.INSTANCE, graph.imageHttp, graph.platform.dirs))
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("home.library.Movies")).fetchSemanticsNodes().isNotEmpty() }
        // Real time: the image loader runs off the test clock.
        val deadline = System.nanoTime() + 10_000_000_000L
        fun tileAsked() = imageRequests.any { q -> (q["fillHeight"]?.toInt() ?: Int.MAX_VALUE) < (q["fillWidth"]?.toInt() ?: 0) } // 16:9, not the 2:3 poster
        while (!tileAsked() && System.nanoTime() < deadline) Thread.sleep(50)
        assertTrue(tileAsked(), "the tile asked for the newest item's poster at 16:9: $imageRequests")
    }

    @Test
    fun libraryPostersShowTheNewProgressAfterPlayback() = runComposeUiTest {
        fun library(positionTicks: Long) = server.json(
            "/Users/u1/Items",
            """{"Items":[{"Id":"m1","Name":"Test Movie","Type":"Movie","RunTimeTicks":600000000,""" +
                """"UserData":{"PlaybackPositionTicks":$positionTicks}}],"TotalRecordCount":1}""",
        )
        library(60_000_000) // 10 %
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","Overview":"A test."}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val graph = runBlocking {
            AppGraph.create(FakePlatformServices(player = player), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
        }
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.resetTo(Route.Library("l1", "Movies", "movies")) }
        waitUntil { onAllNodes(hasTestTag("poster.Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("poster.progress", useUnmergedTree = true).assert(hasProgress(0.1f))
        onNodeWithTag("poster.Test Movie").performClick()
        waitUntil { onAllNodes(hasTestTag("details.play")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.back").performClick() // looked at, not played: nothing to refresh
        waitUntil { onAllNodes(hasTestTag("poster.Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { assertEquals(1, server.requests.count { it.url.encodedPath == "/Users/u1/Items" }) }

        onNodeWithTag("poster.Test Movie").performClick()
        waitUntil { onAllNodes(hasTestTag("details.play")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("details.play").performClick()
        waitUntil { player.opened != null }
        library(360_000_000) // watched on to 60 %
        onNodeWithTag("player.close").performClick()
        waitUntil { onAllNodes(hasTestTag("details.play")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.back").performClick()
        waitUntil {
            onAllNodes(hasTestTag("poster.progress") and hasProgress(0.6f), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val refresh = server.requests.filter { it.url.encodedPath == "/Users/u1/Items" }.drop(1).single()
        assertEquals("m1", refresh.url.parameters["Ids"]) // just the played movie
    }

    private fun episodeJson(positionTicks: Long) =
        """{"Id":"e1","Name":"Pilot","Type":"Episode","SeriesId":"s1","RunTimeTicks":600000000,"MediaSources":[{"Id":"ms1"}],""" +
            """"UserData":{"PlaybackPositionTicks":$positionTicks}}"""

    private fun serveSeries(positionTicks: Long) {
        server.json("/Users/u1/Items/s1", """{"Id":"s1","Name":"Test Show","Type":"Series"}""")
        server.json("/Shows/s1/Seasons", """{"Items":[{"Id":"se1","Name":"Season 1","Type":"Season","IndexNumber":1}],"TotalRecordCount":1}""")
        server.json("/Shows/s1/Episodes", """{"Items":[${episodeJson(positionTicks)}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/e1", episodeJson(positionTicks))
        server.json("/Users/u1/Items", """{"Items":[${episodeJson(positionTicks)}],"TotalRecordCount":1}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.openApp(player: FakeVideoPlayer): AppGraph {
        val g = runBlocking {
            AppGraph.create(FakePlatformServices(player = player), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
        }
        runBlocking { g.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(g) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        return g
    }

    private fun androidx.compose.ui.test.ComposeUiTest.waitForTag(tag: String) =
        waitUntil { onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun episodeRowsShowTheNewWatchStateAfterPlayback() = runComposeUiTest {
        serveSeries(positionTicks = 0)
        val player = FakeVideoPlayer()
        val g = openApp(player)
        runOnIdle { g.navigator.resetTo(Route.Series("s1")) }
        waitForTag("episode.e1")
        onNodeWithTag("episode.progress.e1", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("episode.restart.e1", useUnmergedTree = true).assertDoesNotExist()

        onNodeWithTag("episode.e1").performClick()
        waitUntil { player.opened != null }
        serveSeries(positionTicks = 300_000_000) // watched on to 50 %
        onNodeWithTag("player.close").performClick()
        waitForTag("episode.progress.e1")
        waitForTag("episode.restart.e1")
        val refresh = server.requests.filter { it.url.encodedPath == "/Users/u1/Items" }.single()
        assertEquals("e1,s1", refresh.url.parameters["Ids"]?.split(",")?.sorted()?.joinToString(",")) // just the watched episode and its series
    }

    @Test
    fun theEpisodeRefreshWaitsForTheStopReport() = runComposeUiTest {
        serveSeries(positionTicks = 0)
        // The server takes the new position only when the stop report arrives, a moment after the close.
        server.on("/Sessions/Playing/Stopped") {
            delay(300)
            server.json("/Users/u1/Items", """{"Items":[${episodeJson(300_000_000)}],"TotalRecordCount":1}""")
            respond("", HttpStatusCode.NoContent)
        }
        val player = FakeVideoPlayer()
        val g = openApp(player)
        runOnIdle { g.navigator.resetTo(Route.Series("s1")) }
        waitForTag("episode.e1")
        onNodeWithTag("episode.e1").performClick()
        waitUntil { player.opened != null }
        onNodeWithTag("player.close").performClick()
        waitUntil(timeoutMillis = 3_000) { onAllNodes(hasTestTag("episode.progress.e1"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun restartOnAnEpisodePlaysFromTheStartAndARowTapFromTheResumePoint() = runComposeUiTest {
        serveSeries(positionTicks = 300_000_000)
        val player = FakeVideoPlayer()
        val g = openApp(player)
        runOnIdle { g.navigator.resetTo(Route.Series("s1")) }
        waitForTag("episode.restart.e1")
        onNodeWithTag("episode.restart.e1", useUnmergedTree = true).performClick()
        waitUntil { player.opened != null }
        assertEquals(0L, player.opened?.third)
        onNodeWithTag("player.close").performClick()
        waitForTag("episode.e1")
        player.opened = null
        onNodeWithTag("episode.e1").performClick()
        waitUntil { player.opened != null }
        assertEquals(30_000L, player.opened?.third)
    }

    @Test
    fun restartOnAMoviePlaysFromTheStartAndPlayFromTheResumePoint() = runComposeUiTest {
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}],"UserData":{"PlaybackPositionTicks":300000000}}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val g = openApp(player)
        runOnIdle { g.navigator.resetTo(Route.Movie("m1")) }
        waitForTag("details.restart")
        onNodeWithTag("details.restart").performClick()
        waitUntil { player.opened != null }
        assertEquals(0L, player.opened?.third)
        onNodeWithTag("player.close").performClick()
        waitForTag("details.play")
        player.opened = null
        onNodeWithTag("details.play").performClick()
        waitUntil { player.opened != null }
        assertEquals(30_000L, player.opened?.third)
    }

    @Test
    fun movieDetailsShowRestartAfterWatchingPartOfIt() = runComposeUiTest {
        fun movie(ticks: Long) = server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}],"UserData":{"PlaybackPositionTicks":$ticks}}""")
        movie(0)
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        server.on("/Sessions/Playing/Stopped") { respond("", HttpStatusCode.NoContent) }
        val player = FakeVideoPlayer()
        val g = openApp(player)
        runOnIdle { g.navigator.resetTo(Route.Movie("m1")) }
        waitForTag("details.play")
        onNodeWithTag("details.restart").assertDoesNotExist()
        onNodeWithTag("details.play").performClick()
        waitUntil { player.opened != null }
        movie(300_000_000)
        onNodeWithTag("player.close").performClick()
        waitForTag("details.restart")
    }

    private fun hasProgress(fraction: Float) = SemanticsMatcher("progress $fraction") { node ->
        node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current?.let { kotlin.math.abs(it - fraction) < 0.001f } == true
    }

    @Test
    fun playOpensThePlayerAndCloseReturns() = runComposeUiTest {
        server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/Latest", """[{"Id":"m1","Name":"Test Movie","Type":"Movie"}]""")
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","Overview":"A test."}""")
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("poster.Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("poster.Test Movie").performClick()
        waitUntil { onAllNodes(hasTestTag("details.play")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("details.play").performClick()
        // The test platform has no player.
        waitUntil { onAllNodes(hasText("Playback isn't supported on this device yet.")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("nav.back").assertDoesNotExist()
        // Meanwhile the position moved (as it does after watching): the details show it on return.
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","UserData":{"PlaybackPositionTicks":300000000}}""")
        onNodeWithTag("player.close").performClick()
        waitUntil { onAllNodes(hasText("Resume 0:30")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("screen.player").assertDoesNotExist()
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
    fun settingsOpenFromTheSidebarAndAChoiceIsKept() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("nav.settings")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.settings").performClick()
        onNodeWithTag("settings.afterEpisode.PlayNext").assertIsSelected()
        onNodeWithTag("settings.afterEpisode.Ask").performClick()
        onNodeWithTag("settings.afterEpisode.Ask").assertIsSelected()
        assertEquals(AfterEpisode.Ask, graph.settings.afterEpisode.value.value)
        runOnIdle { assertTrue(graph.navigator.systemBack()) } // Android's Back goes Home, as from every place of the sidebar
        onNodeWithTag("screen.home").assertExists()
        onNodeWithTag("nav.settings").performClick()
        onNodeWithTag("settings.afterEpisode.Ask").assertIsSelected()
    }

    @Test
    fun theOverscrollSwitchWorksAtOnceOnTheScreenAlreadyShown() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        val platform = PulledPastTheEnd()
        setContent { CompositionLocalProvider(LocalOverscrollFactory provides platform) { Box(Modifier.size(400.dp, 300.dp)) { App(graph) } } }
        waitUntil { onAllNodes(hasTestTag("nav.menu")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.resetTo(Route.Settings) }
        val switch = onNodeWithTag("settings.overscrollEffects")
        fun pull(): Boolean {
            platform.pulled = false
            onNodeWithTag("screen.settings").performTouchInput { swipeDown() }
            return runOnIdle { platform.pulled }
        }
        assertFalse(pull(), "an effect although nobody turned it on")
        for (on in listOf(true, false, true)) {
            switch.performScrollTo().performClick()
            assertEquals(on, pull())
        }
    }

    @Test
    fun onDesktopThereIsNoOverscrollSwitch() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("nav.settings")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.settings").performClick()
        onNodeWithTag("screen.settings").assertExists()
        onNodeWithTag("settings.overscrollEffects").assertDoesNotExist()
    }

    @Test
    fun onAPhoneSettingsOpenFromTheDrawer() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { Box(Modifier.size(400.dp, 800.dp)) { App(graph) } }
        waitUntil { onAllNodes(hasTestTag("nav.menu")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.menu").performClick()
        waitUntil { onAllNodes(hasTestTag("nav.settings")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.settings").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.settings")).fetchSemanticsNodes().isNotEmpty() }
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("nav.menu").assertExists()
    }

    @Test
    fun theChoiceOnTheSettingsScreenIsWhatTheEndOfAnEpisodeDoes() = runComposeUiTest {
        serveSeries(positionTicks = 0)
        server.json("/Shows/s1/Episodes", """{"Items":[${episodeJson(0)},{"Id":"e2","Name":"Second","Type":"Episode","SeriesId":"s1","IndexNumber":2}],"TotalRecordCount":2}""")
        val player = FakeVideoPlayer()
        val g = openApp(player)
        val ended = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        for (choice in listOf(AfterEpisode.Ask, AfterEpisode.Exit)) {
            onNodeWithTag("nav.settings").performClick()
            onNodeWithTag("settings.afterEpisode.$choice").performClick()
            runOnIdle { g.navigator.push(Route.Player("e1")) }
            waitUntil { player.calls.count { it == "open" } == if (choice == AfterEpisode.Ask) 1 else 2 }
            player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 59_000, durationMs = 60_000)
            waitForIdle()
            player.state.value = ended
            if (choice == AfterEpisode.Ask) {
                waitUntil { onAllNodes(hasTestTag("nextQuestion.play")).fetchSemanticsNodes().isNotEmpty() }
                runOnIdle { assertTrue(g.navigator.systemBack()) } // Android's Back is "Exit"
            }
            waitUntil { onAllNodes(hasTestTag("screen.settings")).fetchSemanticsNodes().isNotEmpty() }
        }
        assertEquals(2, player.calls.count { it == "open" }) // the second episode never played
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

    @Test
    fun aDownloadedMoviePlaysFromItsFileWhenTheServerIsGone() = runComposeUiTest {
        val bytes = ByteArray(100_000) { it.toByte() }
        val movie = BaseItemDto(
            id = "m1", name = "Test Movie", type = "Movie", overview = "A test.",
            mediaSources = listOf(MediaSourceInfo("m1", "mkv", bytes.size.toLong())),
        )
        server.json("/Users/u1/Items/m1", ApiJson.encodeToString(BaseItemDto.serializer(), movie))
        val range = RangeServer(bytes)
        server.on("/Videos/m1/stream") { range.handle(this, it) }
        val player = FakeVideoPlayer()
        val graph = runBlocking {
            AppGraph.create(FakePlatformServices(player = player), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
        }
        runBlocking {
            graph.start()
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            graph.downloadManager.requestItem("m1")
        }
        waitUntil(timeoutMillis = 10_000) { runBlocking { graph.downloadManager.localMedia("m1") } != null }
        server.on("/Users/u1/Items/m1") { throw java.io.IOException("offline") }
        setContent { App(graph) }
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitUntil(timeoutMillis = 10_000) { player.opened != null }
        val source = player.opened!!.first
        assertTrue(source is PlaybackSource.Local, "played $source")
    }

    @Test
    fun homeLoadsByItselfWhenTheServerComesBack() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        runBlocking { graph.start() } // watches the connection
        // As on an iPhone's first launch, before local network access is allowed.
        for (path in listOf("/System/Info/Public", "/UserViews", "/Users/u1/Items/Resume")) server.on(path) { throw java.io.IOException("offline") }
        setContent { App(graph) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { graph.connectivity.state.value == ConnectionState.Offline }
        server.publicInfo()
        server.json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        server.json("/Users/u1/Items/Resume", """{"Items":[{"Id":"m1","Name":"Test Movie","Type":"Movie"}],"TotalRecordCount":1}""")
        graph.connectivity.reportFailure() // the next periodic check, without the 30 s wait
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Test Movie")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Retry").assertDoesNotExist()
    }
}

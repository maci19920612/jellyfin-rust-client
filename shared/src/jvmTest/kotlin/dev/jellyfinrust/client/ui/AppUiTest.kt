package dev.jellyfinrust.client.ui

import androidx.compose.foundation.LocalOverscrollFactory
import kotlinx.coroutines.awaitCancellation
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
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.ItemsResult
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.testing.RangeServer
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.platform.LocalNetworkAccess
import dev.jellyfinrust.client.platform.LocalNetworkAnswer
import dev.jellyfinrust.client.platform.LocalNetworkPermission
import dev.jellyfinrust.client.platform.LocalNetworkWay
import dev.jellyfinrust.client.testing.FakePlatformServices
import kotlinx.coroutines.flow.MutableStateFlow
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
import dev.jellyfinrust.client.playback.TakenOver
import dev.jellyfinrust.client.playback.TakenOverBy
import kotlin.test.AfterTest
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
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
        waitUntil { resumeRequests() == 1 } // the first load looks for a saved copy before it asks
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
    fun theLockEndsWhenThePlayerCloses() = runComposeUiTest {
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie"}""")
        val graph = openApp(FakeVideoPlayer())
        fun shown(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitUntil { shown("player.lock") }
        onNodeWithTag("player.lock").performClick()
        waitUntil { shown("player.unlock") }
        runOnIdle { graph.navigator.pop() }
        waitUntil { shown("screen.home") }
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitUntil { shown("player.lock") }
        onNodeWithTag("player.unlock").assertDoesNotExist()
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
        onNodeWithTag("screen.title").assertTextEquals("Settings")
        onNodeWithTag("nav.back").assertDoesNotExist()
        onNodeWithTag("settings.afterEpisode").performClick()
        onNodeWithTag("screen.settings").assertDoesNotExist()
        onNodeWithTag("screen.title").assertTextEquals("When an episode ends")
        onNodeWithTag("settings.afterEpisode.PlayNext").assertIsSelected()
        mainClock.advanceTimeBy(500) // later than a double click
        onNodeWithTag("settings.afterEpisode.Ask").performClick()
        onNodeWithTag("settings.afterEpisode.Ask").assertIsSelected()
        assertEquals(AfterEpisode.Ask, graph.settings.afterEpisode.value.value)
        onNodeWithContentDescription("Back").performClick()
        onNodeWithTag("settings.afterEpisode").assertTextContains("Ask") // the list says what was chosen
        onNodeWithTag("settings.afterEpisode").performClick()
        runOnIdle { assertTrue(graph.navigator.systemBack()) } // Android's Back leads to the list too
        onNodeWithTag("screen.settings").assertExists()
        runOnIdle { assertTrue(graph.navigator.systemBack()) } // Android's Back goes Home, as from every place of the sidebar
        onNodeWithTag("screen.home").assertExists()
        onNodeWithTag("screen.title").assertDoesNotExist() // Home has titles of its own
        onNodeWithTag("nav.settings").performClick()
        onNodeWithTag("settings.afterEpisode").assertTextContains("Ask")
    }

    @Test
    fun theOverscrollSwitchWorksAtOnceOnTheScreenAlreadyShown() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        val platform = PulledPastTheEnd()
        setContent { CompositionLocalProvider(LocalOverscrollFactory provides platform) { Box(Modifier.size(400.dp, 110.dp)) { App(graph) } } } // too low for the one switch, so it scrolls
        waitUntil { onAllNodes(hasTestTag("nav.menu")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.resetTo(Route.Settings) }
        onNodeWithTag("settings.experimental").performScrollTo().performClick()
        mainClock.advanceTimeBy(500) // later than a double click
        onNodeWithTag("screen.title").assertTextEquals("Experimental")
        val switch = onNodeWithTag("settings.overscrollEffects")
        fun pull(): Boolean {
            platform.pulled = false
            onNodeWithTag("screen.settings.experimental").performTouchInput { swipeDown() }
            return runOnIdle { platform.pulled }
        }
        assertFalse(pull(), "an effect although nobody turned it on")
        for (on in listOf(true, false, true)) {
            switch.performScrollTo().performClick()
            assertEquals(on, pull())
        }
    }

    /** Signed in, on the settings list, with a platform that has an overscroll effect and so the Experimental row. */
    private fun ComposeUiTest.openSettings(width: () -> Dp) {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { CompositionLocalProvider(LocalOverscrollFactory provides PulledPastTheEnd()) { Box(Modifier.requiredSize(width(), 700.dp)) { App(graph) } } }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.resetTo(Route.Settings) }
        onNodeWithTag("screen.settings").assertExists()
    }

    @Test
    fun aDoubleClickOnTheRowOfASettingOnlyOpensIt() = runComposeUiTest {
        openSettings { 1000.dp }
        graph.settings.afterEpisode.set(AfterEpisode.Exit)
        val row = onNodeWithTag("settings.afterEpisode")
        val spot = row.fetchSemanticsNode().boundsInRoot
        row.performMouseInput { doubleClick() }
        val option = onNodeWithTag("settings.afterEpisode.PlayNext")
        assertTrue(option.fetchSemanticsNode().boundsInRoot.contains(spot.center), "the second click does not land on an option: this test proves nothing")
        assertEquals(AfterEpisode.Exit, graph.settings.afterEpisode.value.value)
        assertEquals(2, graph.navigator.entries.size)
        // Nor does a third click right after it; a click a moment later counts.
        mainClock.advanceTimeBy(500)
        option.performMouseInput { click() }
        assertEquals(AfterEpisode.PlayNext, graph.settings.afterEpisode.value.value)
    }

    @Test
    fun aBurstOfTapsOnTheRowOfASettingOnlyOpensIt() = runComposeUiTest {
        openSettings { 400.dp }
        graph.settings.afterEpisode.set(AfterEpisode.Exit)
        val spot = onNodeWithTag("settings.afterEpisode").fetchSemanticsNode().boundsInRoot.center
        onRoot().performTouchInput { repeat(4) { click(spot); advanceEventTime(100) } }
        onNodeWithTag("screen.settings.afterEpisode").assertExists()
        assertEquals(AfterEpisode.Exit, graph.settings.afterEpisode.value.value)
        assertEquals(2, graph.navigator.entries.size)
    }

    @Test
    fun aDoubleTapOnTheExperimentalRowTurnsNothingOn() = runComposeUiTest {
        openSettings { 400.dp }
        // The switch comes up where the first row was; tap the second row, then there.
        val first = onNodeWithTag("settings.afterEpisode").fetchSemanticsNode().boundsInRoot.center
        val row = onNodeWithTag("settings.experimental").fetchSemanticsNode().boundsInRoot.center
        onRoot().performTouchInput { click(row); advanceEventTime(100); click(first) }
        val switch = onNodeWithTag("settings.overscrollEffects")
        assertTrue(switch.fetchSemanticsNode().boundsInRoot.contains(first))
        switch.assertIsOff()
        mainClock.advanceTimeBy(500)
        switch.performClick()
        switch.assertIsOn()
    }

    @Test
    fun theKeyboardAndAScreenReaderCanChooseRightAfterTheScreenOpened() = runComposeUiTest {
        openSettings { 1000.dp }
        onNodeWithTag("settings.afterEpisode").performTouchInput { click() }
        onNodeWithTag("settings.afterEpisode.Ask").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(AfterEpisode.Ask, graph.settings.afterEpisode.value.value)
        onNodeWithTag("settings.afterEpisode.Exit").requestFocus().performKeyInput { pressKey(Key.Enter) }
        assertEquals(AfterEpisode.Exit, graph.settings.afterEpisode.value.value)
    }

    @Test
    fun theSidebarKeepsSettingsSelectedOnTheirOwnScreens() = runComposeUiTest {
        openSettings { 1000.dp }
        for (route in listOf(Route.AfterEpisodeSetting, Route.ExperimentalSettings)) {
            onNodeWithTag("nav.settings").assertIsSelected()
            onNodeWithTag("nav.home").assertIsNotSelected()
            runOnIdle { graph.navigator.push(route) }
            onNodeWithTag("nav.settings").assertIsSelected()
            runOnIdle { graph.navigator.pop() }
        }
        runOnIdle { graph.navigator.resetTo(Route.Home) }
        onNodeWithTag("nav.settings").assertIsNotSelected()
        onNodeWithTag("nav.home").assertIsSelected()
        onNodeWithTag("nav.signOut").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected)) // an action, not a place
    }

    @Test
    fun inANarrowWindowTheNamesOfTheSettingsScreensStartWhereTheRowsTextDoes() = runComposeUiTest {
        openSettings { 400.dp }
        val text = onNodeWithText("Play next automatically", useUnmergedTree = true).getUnclippedBoundsInRoot().left
        val starts = listOf(Route.Settings, Route.AfterEpisodeSetting, Route.ExperimentalSettings).map { route ->
            runOnIdle { graph.navigator.resetTo(Route.Settings); if (route != Route.Settings) graph.navigator.push(route) }
            onNodeWithTag("screen.title").getUnclippedBoundsInRoot().left
        }
        assertEquals(listOf(text, text, text), starts)
    }

    @Test
    fun aSettingsScreenStaysWhenTheWindowTurnsWideAndNarrowAgain() = runComposeUiTest {
        var width by mutableStateOf(400.dp)
        openSettings { width }
        runOnIdle { graph.navigator.push(Route.AfterEpisodeSetting) }
        for (next in listOf(400.dp, 1000.dp, 400.dp)) {
            width = next
            onNodeWithTag("sidebar").run { if (next == 1000.dp) assertExists() else assertDoesNotExist() }
            onNodeWithTag("screen.title").assertTextEquals("When an episode ends") // fails if there are two
            onNodeWithTag("nav.back").assertExists()
            onNodeWithTag("screen.settings.afterEpisode").assertExists()
        }
    }

    @Test
    fun inAWideWindowALongNameKeepsClearOfTheLineUnderIt() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        // Letters so large that the name takes two lines.
        setContent { CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 4f)) { Box(Modifier.requiredSize(800.dp, 700.dp)) { App(graph) } } }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.resetTo(Route.Settings); graph.navigator.push(Route.AfterEpisodeSetting) }
        onNodeWithTag("sidebar").assertExists()
        val title = onNodeWithTag("screen.title").getUnclippedBoundsInRoot()
        assertTrue(title.bottom - title.top > 150.dp, "the name is on one line: $title")
        assertTrue(title.right <= 800.dp)
        val line = onAllNodesWithTag("settings.divider")[0].getUnclippedBoundsInRoot()
        assertTrue(line.top - title.bottom >= 6.dp, "$title touches $line")
        assertTrue(title.top >= 6.dp, "$title")
    }

    @Test
    fun onDesktopThereAreNoExperimentalSettings() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("nav.settings")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("nav.settings").performClick()
        onNodeWithTag("screen.settings").assertExists()
        onNodeWithTag("settings.experimental").assertDoesNotExist()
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
        onNodeWithTag("settings.afterEpisode").performClick()
        onNodeWithTag("nav.menu").assertDoesNotExist() // the way back takes its place
        onNodeWithTag("screen.title").assertTextEquals("When an episode ends")
        onNodeWithContentDescription("Back").performClick()
        onNodeWithTag("screen.settings").assertExists()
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
            onNodeWithTag("settings.afterEpisode").performClick()
            mainClock.advanceTimeBy(500) // later than a double click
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
            waitUntil { onAllNodes(hasTestTag("screen.settings.afterEpisode")).fetchSemanticsNodes().isNotEmpty() }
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

    @Test
    fun aLibrarySwipedDownShowsWhatTheServerHasNowAndNeverTheSavedCopyInItsPlace() = runComposeUiTest {
        fun serve(vararg ids: Int) = server.json("/Users/u1/Items", """{"Items":[${ids.joinToString { """{"Id":"m$it","Name":"Movie $it","Type":"Movie"}""" }}],"TotalRecordCount":${ids.size}}""")
        serve(1, 2)
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitForTag("screen.home")
        runOnIdle { graph.navigator.resetTo(Route.Library("l1", "Movies", "movies")) }
        waitForTag("poster.Movie 1")
        fun asked() = server.requests.count { it.url.encodedPath == "/Users/u1/Items" }
        fun checked() = server.requests.count { it.url.encodedPath == "/System/Info/Public" }
        fun swipe() = onNodeWithTag("library.grid").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }

        serve(2, 3)
        val checks = checked()
        swipe()
        waitForTag("poster.Movie 3")
        waitForTag("refresh.idle")
        onNodeWithTag("poster.Movie 1").assertDoesNotExist()
        assertTrue(checked() > checks, "the server was not checked first")

        // The next answer only reaches the saved copy: a refresh that fails must not show that as the server's.
        serve(4)
        runBlocking { graph.libraryRepository.page("l1", "movies", 0, 50) }
        server.on("/Users/u1/Items") { respond("", HttpStatusCode.InternalServerError) }
        val before = asked()
        swipe()
        waitUntil { asked() > before }
        waitForTag("refresh.idle")
        onNodeWithTag("poster.Movie 3").assertExists()
        onNodeWithTag("poster.Movie 4").assertDoesNotExist()
    }

    @Test
    fun whatWasSeenIsShownAtOnceWhileTheServerHangsAndRefreshesWhenItIsBack() = runComposeUiTest {
        fun serve(name: String) {
            server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
            server.json("/Users/u1/Items/Latest", """[{"Id":"m1","Name":"$name","Type":"Movie"}]""")
            server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"$name","Type":"Movie","Overview":"About $name."}""")
        }
        serve("Test Movie")
        val hung = listOf("/UserViews", "/Users/u1/Items/Latest", "/Users/u1/Items/m1", "/Users/u1/Items/Resume", "/Shows/NextUp")
        runBlocking {
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            graph.libraryRepository.home()
            graph.libraryRepository.item("m1")
        }
        for (path in hung) server.on(path) { awaitCancellation() } // the connection is accepted, and nothing comes
        setContent { App(graph) }
        waitForTag("poster.Test Movie")
        runOnIdle { graph.navigator.push(Route.Movie("m1")) }
        waitUntil { onAllNodes(hasText("About Test Movie.")).fetchSemanticsNodes().isNotEmpty() }

        server.json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
        server.json("/Shows/NextUp", """{"Items":[],"TotalRecordCount":0}""")
        serve("New Name")
        onNodeWithTag("screen.movie").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }
        waitUntil { onAllNodes(hasText("About New Name.")).fetchSemanticsNodes().isNotEmpty() }
        waitForTag("refresh.idle")
    }

    private val offlineMessage = hasText("Offline mode", substring = true)

    /** Home in a window [width] wide, with the server gone from the start; returns once the app knows. */
    private fun ComposeUiTest.homeWithoutServer(width: Int) {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        runBlocking { graph.start() } // watches the connection
        // Home's calls fail too: one that succeeds says the server is there.
        for (path in listOf("/System/Info/Public", "/UserViews", "/Users/u1/Items/Resume")) server.on(path) { throw java.io.IOException("offline") }
        graph.connectivity.reportFailure()
        setContent { Box(Modifier.size(width.dp, 800.dp)) { App(graph) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(offlineMessage).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun homeSaysThatTheAppIsOfflineAndStopsWhenTheServerIsBack() = runComposeUiTest {
        homeWithoutServer(width = 1000)
        onNodeWithTag("screen.home").assertExists()
        server.publicInfo()
        graph.connectivity.reportFailure() // the next periodic check, without the 30 s wait
        waitUntil(timeoutMillis = 10_000) { onAllNodes(offlineMessage).fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("screen.home").assertExists()
    }

    @Test
    fun onAPhoneTheOfflineIndicatorSitsBetweenTheBarAndHome() = runComposeUiTest {
        homeWithoutServer(width = 360)
        val bar = onNodeWithTag("nav.bar").getUnclippedBoundsInRoot()
        val indicator = onNode(offlineMessage).getUnclippedBoundsInRoot()
        val home = onNodeWithTag("screen.home").getUnclippedBoundsInRoot()
        assertEquals(bar.bottom, indicator.top)
        assertEquals(indicator.bottom, home.top)
    }

    @Test
    fun onlyHomeShowsTheOfflineIndicator() = runComposeUiTest {
        homeWithoutServer(width = 1000)
        runOnIdle { graph.navigator.resetTo(Route.Downloads) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("screen.downloads")).fetchSemanticsNodes().isNotEmpty() }
        onNode(offlineMessage).assertDoesNotExist()
        // The live region stays, so the message coming back inside it is a change that screen readers announce.
        val region = onNodeWithTag("offline.region").fetchSemanticsNode().id
        runOnIdle { graph.navigator.resetTo(Route.Home) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(offlineMessage).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(region, onNodeWithTag("offline.region").fetchSemanticsNode().id)
    }

    @Test
    fun homeDoesNotSayOfflineBeforeTheFirstAnswer() = runComposeUiTest {
        // Signed in, but the connection isn't checked yet and no call has an answer: Unknown.
        for (path in listOf("/UserViews", "/Users/u1/Items/Resume")) server.on(path) { awaitCancellation() }
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(ConnectionState.Unknown, graph.connectivity.state.value)
        onNode(offlineMessage).assertDoesNotExist()
    }

    @Test
    fun theSavedHomeIsSwipedDownUnderTheOfflineIndicatorWhichGoesOnceTheServerAnswers() = runComposeUiTest {
        server.json("/Users/u1/Items/Resume", """{"Items":[{"Id":"m1","Name":"Test Movie","Type":"Movie"}],"TotalRecordCount":1}""")
        runBlocking {
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            graph.libraryRepository.home() // seen before, so there is a saved copy
        }
        homeWithoutServer(width = 360)
        waitForTag("poster.Test Movie")
        fun checked() = server.requests.count { it.url.encodedPath == "/System/Info/Public" }
        fun swipe() = onNodeWithTag("home.list").performTouchInput { swipeDown(startY = 10f, endY = height * 0.9f) }

        // The indicator of the pull comes in under the strip, not over it.
        val strip = onNode(offlineMessage).getUnclippedBoundsInRoot()
        assertTrue(onNodeWithTag("screen.home").getUnclippedBoundsInRoot().top >= strip.bottom)
        val before = checked()
        swipe()
        waitUntil { checked() > before }
        waitForTag("refresh.idle")
        onNode(offlineMessage).assertExists()
        onNodeWithTag("poster.Test Movie").assertExists()

        server.publicInfo()
        server.json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        server.json("/Users/u1/Items/Resume", """{"Items":[{"Id":"m2","Name":"New Movie","Type":"Movie"}],"TotalRecordCount":1}""")
        swipe()
        waitForTag("poster.New Movie")
        onNode(offlineMessage).assertDoesNotExist()
    }

    @Test
    fun theSettingsScreensDoNotShowTheOfflineIndicator() = runComposeUiTest {
        homeWithoutServer(width = 1000)
        for (route in listOf(Route.Settings, Route.AfterEpisodeSetting)) {
            runOnIdle { graph.navigator.push(route) }
            onNodeWithTag("screen.title").assertExists()
            assertEquals(ConnectionState.Offline, graph.connectivity.state.value)
            onNode(offlineMessage).assertDoesNotExist()
            assertEquals(0.dp, onNodeWithTag("offline.region").getUnclippedBoundsInRoot().let { it.bottom - it.top })
        }
    }

    @Test
    fun offlineTheLibraryListsTheDownloadedMovieFirstAndOnlineInItsPlace() = runComposeUiTest {
        // 60 movies in two pages; the downloaded one is on the second, which the grid doesn't load by itself.
        var movies = (0 until 60).map { BaseItemDto(id = "m$it", name = "Movie $it", type = "Movie") }
        val bytes = ByteArray(1_000)
        server.json("/UserViews", """{"Items":[{"Id":"l1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}],"TotalRecordCount":1}""")
        server.json("/Users/u1/Items/Latest", "[]")
        server.on("/Users/u1/Items") {
            val start = it.url.parameters["StartIndex"]?.toInt() ?: 0
            respond(
                ApiJson.encodeToString(ItemsResult.serializer(), ItemsResult(movies.drop(start).take(50), 60, start)),
                HttpStatusCode.OK, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType, "application/json"),
            )
        }
        server.json(
            "/Users/u1/Items/m55",
            ApiJson.encodeToString(BaseItemDto.serializer(), movies[55].copy(locationType = "FileSystem", mediaSources = listOf(MediaSourceInfo("m55", "mkv", bytes.size.toLong())))),
        )
        val range = RangeServer(bytes)
        server.on("/Videos/m55/stream") { range.handle(this, it) }
        runBlocking {
            graph.start()
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            graph.downloadManager.requestItem("m55")
            for (start in listOf(0, 50)) graph.libraryRepository.page("l1", "movies", start, 50) // as the background sync does
        }
        waitUntil(timeoutMillis = 10_000) { runBlocking { graph.downloadManager.localMedia("m55") } != null }
        setContent { Box(Modifier.size(400.dp, 800.dp)) { App(graph) } }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.resetTo(Route.Library("l1", "Movies", "movies")) }
        waitForTag("poster.Movie 0")
        onNodeWithTag("library.available").assertDoesNotExist()

        server.on("/System/Info/Public") { throw java.io.IOException("offline") }
        graph.connectivity.reportFailure()
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("library.available")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("poster.Movie 55").assertIsDisplayed().assertIsEnabled()
        onNodeWithTag("poster.Movie 0").assertIsNotEnabled()

        server.publicInfo()
        graph.connectivity.reportFailure() // the next periodic check, without the 30 s wait
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("library.available")).fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("poster.Movie 0").assertIsDisplayed().assertIsEnabled()
        onNodeWithTag("poster.Movie 55").assertDoesNotExist()

        // Offline again, and swiped down: first with the server still away, then with it back and a movie more.
        server.on("/System/Info/Public") { throw java.io.IOException("offline") }
        graph.connectivity.reportFailure()
        waitForTag("library.available")
        fun checked() = server.requests.count { it.url.encodedPath == "/System/Info/Public" }
        fun swipe() = onNodeWithTag("library.available").performTouchInput { swipeDown(startY = 5f, endY = 500f) }
        val checks = checked()
        swipe()
        waitUntil(timeoutMillis = 10_000) { checked() > checks }
        waitForTag("refresh.idle")
        onNodeWithTag("poster.Movie 55").assertIsDisplayed().assertIsEnabled()
        server.publicInfo()
        movies = listOf(BaseItemDto(id = "new", name = "Newest", type = "Movie")) + movies
        swipe()
        waitForTag("poster.Newest")
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("library.available")).fetchSemanticsNodes().isEmpty() }
        waitForTag("refresh.idle")
        onNodeWithTag("poster.Newest").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun continuingHereStopsTheOtherDeviceAndPlaysFromWhereItWas() = runComposeUiTest {
        val player = FakeVideoPlayer()
        val graph = runBlocking {
            AppGraph.create(FakePlatformServices(player = player), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
        }
        // The other device reported 100 s; when asked to pause it is at 107 s.
        val item = """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}"""
        val commands = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.on("/Sessions") {
            val at = if (commands.isEmpty()) 100 else 107
            val playing = if (commands.any { it.startsWith("Stop") }) "" else """"NowPlayingItem":$item,"""
            respond("""[{"Id":"s9","UserId":"u1","DeviceId":"tv","DeviceName":"Living Room TV",$playing"PlayState":{"PositionTicks":${at}0000000,"IsPaused":${commands.isNotEmpty()}},"LastPlaybackCheckIn":"t${commands.size}"}]""")
        }
        for (command in listOf("Pause", "Stop")) server.on("/Sessions/s9/Playing/$command") { request ->
            commands += command + (request.url.parameters["takenOver"]?.let { " takenOver=$it" } ?: "")
            respond("", HttpStatusCode.NoContent)
        }
        server.json("/Users/u1/Items/m1", item)
        server.json("/Users/u1/Items/Resume", """{"Items":[$item],"TotalRecordCount":1}""")
        server.on("/Sessions/Playing") { respond("", HttpStatusCode.NoContent) }
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag("home.continueHere")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Playing on Living Room TV").assertExists()
        onNodeWithTag("home.continueHere").performClick()
        waitUntil(timeoutMillis = 5_000) { player.opened != null }
        assertEquals(107_000, player.opened?.third)
        assertEquals(listOf("Pause", "Stop takenOver=true"), commands.toList())
        onNodeWithTag("screen.player").assertExists()
    }

    @Test
    fun aTakenOverPlaybackIsToldOnTheScreenBehindThePlayer() = runComposeUiTest {
        runBlocking { graph.start(); graph.sessionRepository.signIn("http://h", "admin", "admin") }
        val taken = TakenOver("Test Movie", TakenOverBy("Living Room TV", "Jellyfin Web"))
        var window by mutableStateOf(1)
        setContent { key(window) { App(graph) } }
        waitForTag("screen.home")
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","MediaSources":[{"Id":"ms1"}]}""")
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitForTag("screen.player")
        graph.takenOver.show(taken) // the stop came, and its report is on its way
        waitForIdle()
        onNodeWithTag("takenOver").assertDoesNotExist()
        runOnIdle { graph.navigator.pop() }
        waitForTag("takenOver.ok")
        window = 2 // the window is made again (an Android rotation)
        waitForTag("takenOver.ok")
        graph.takenOver.show(taken.copy(title = "Another"))
        waitUntil { onAllNodes(hasText("“Another” is now playing on Living Room TV (Jellyfin Web).")).fetchSemanticsNodes().size == 1 }
        onNodeWithTag("takenOver.ok").performClick()
        onNodeWithTag("takenOver").assertDoesNotExist()
        onNodeWithTag("screen.home").assertExists()

        // Something else that is started, and a sign-out, take it away.
        graph.takenOver.show(taken)
        waitForTag("takenOver.ok")
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitForTag("screen.player")
        assertEquals(null, graph.takenOver.current.value)
        runOnIdle { graph.navigator.pop() }
        graph.takenOver.show(taken)
        graph.signOut()
        waitForTag("login.submit")
        waitUntil { graph.takenOver.current.value == null }
        onNodeWithTag("takenOver").assertDoesNotExist()
    }

    @Test
    fun aMissingLocalNetworkPermissionIsExplainedAndCanBeGivenFromHome() = runComposeUiTest {
        val status = MutableStateFlow(LocalNetworkPermission.Granted)
        var needed = true
        var prompts = 0
        var settings = 0
        val networkChange = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val access = object : LocalNetworkAccess {
            override val isRequired = true
            override val statusFlow = status
            override val networkChanges = networkChange
            override suspend fun wayTo(serverUrl: String) = if (needed) LocalNetworkWay.Only else LocalNetworkWay.None
            override suspend fun ensureAllowed(): LocalNetworkAnswer {
                if (status.value == LocalNetworkPermission.Granted) return LocalNetworkAnswer(status.value, asked = false)
                // The question is dismissed, then refused for good, and then Android no longer asks.
                if (++prompts >= 2) status.value = LocalNetworkPermission.PermanentlyDenied
                return LocalNetworkAnswer(status.value, asked = prompts < 3)
            }
            override fun openSettings(): Boolean {
                settings++
                return true
            }
        }
        val localScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val localGraph = runBlocking {
            AppGraph.create(FakePlatformServices(localNetworkAccess = access), localScope, createHttpClient(server.engine))
                .also { it.start() }
        }
        try {
            server.publicInfo()
            server.auth()
            server.json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
            server.json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
            runBlocking { localGraph.sessionRepository.signIn("http://192.168.1.10:8096", "admin", "admin") }
            setContent { App(localGraph) }
            val asks = hasText("Your server is on the local network. Android needs your permission to reach it.")
            val blocked = hasText("Android blocks access to your server on the local network. Allow Nearby devices in the app's permissions.")
            val offline = hasText("Offline mode: only downloaded items can be played")
            fun shown(matcher: androidx.compose.ui.test.SemanticsMatcher) = onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
            waitUntil(timeoutMillis = 10_000) {
                shown(hasTestTag("screen.home")) && localGraph.connectivity.state.value == ConnectionState.Online
            }

            // While the server answers, nothing is said.
            status.value = LocalNetworkPermission.Denied
            waitForIdle()
            assertFalse(shown(asks))

            // Android blocks it.
            server.on("/System/Info/Public") { throw java.io.IOException("blocked") }
            localGraph.connectivity.reportFailure()
            waitUntil(timeoutMillis = 10_000) { shown(asks) }

            // Dismissed: it can be asked again, and the settings stay closed.
            onNodeWithTag("offline.localNetworkAction").assert(hasText("Allow")).performClick()
            waitUntil(timeoutMillis = 10_000) { prompts == 1 }
            waitForIdle()
            assertTrue(shown(asks))

            // Refused for good: that answer doesn't open the settings, the next press does.
            onNodeWithTag("offline.localNetworkAction").performClick()
            waitUntil(timeoutMillis = 10_000) { shown(blocked) }
            assertEquals(2, prompts)
            assertEquals(0, settings)
            onNodeWithTag("offline.localNetworkAction").assert(hasText("Open Settings")).performClick()
            waitUntil(timeoutMillis = 10_000) { settings == 1 }

            // Allowed there: the server is asked at once, and the strip goes.
            server.publicInfo()
            status.value = LocalNetworkPermission.Granted
            waitUntil(timeoutMillis = 10_000) {
                !shown(blocked) && !shown(offline) && localGraph.connectivity.state.value == ConnectionState.Online
            }

            // A server elsewhere that is down is plainly offline.
            needed = false
            status.value = LocalNetworkPermission.Denied
            server.on("/System/Info/Public") { throw java.io.IOException("down") }
            localGraph.connectivity.reportFailure()
            waitUntil(timeoutMillis = 10_000) { shown(offline) }
            assertFalse(shown(asks))

            // Still offline, but now the way leads over the local network (the Wi-Fi is back, or a VPN went).
            needed = true
            mainClock.advanceTimeBy(20_000)
            waitUntil(timeoutMillis = 10_000) { shown(asks) }

            // The device tells of a change: no need to wait for the next look.
            needed = false
            networkChange.tryEmit(Unit)
            waitUntil(timeoutMillis = 10_000) { shown(offline) }
        } finally {
            localScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            localGraph.close()
        }
    }
}

package dev.jellyfinrust.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.ui.components.LocalAppInsets
import dev.jellyfinrust.client.ui.components.LocalBarInsets
import dev.jellyfinrust.client.ui.components.LocalImeInsets
import dev.jellyfinrust.client.ui.navigation.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The whole app with fake window insets: the status bar 30 dp, the navigation bar 48 dp, and what the
 * app keeps clear of (the bars plus a 20 dp cutout at the top and a 300 dp keyboard at the bottom) larger than
 * the bars alone, so a mix-up of the two shows.
 */
@OptIn(ExperimentalTestApi::class)
class AppInsetsUiTest {
    private val server = MockServer().apply {
        publicInfo(); auth()
        json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
    }
    private val graph = runBlocking {
        AppGraph.create(FakePlatformServices(), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
    }

    @AfterTest
    fun resetLoader() = coil3.SingletonImageLoader.reset()

    private val bars = WindowInsets(top = 30.dp, bottom = 48.dp)
    private val safe = WindowInsets(top = 50.dp, bottom = 48.dp)
    private val withKeyboard = WindowInsets(top = 50.dp, bottom = 300.dp)

    private fun ComposeUiTest.app(width: Int, height: Int, appInsets: WindowInsets = safe, ime: WindowInsets = WindowInsets(0)) = setContent {
        Insets(appInsets, ime) { Box(Modifier.size(width.dp, height.dp)) { App(graph) } }
    }

    @Composable
    private fun Insets(app: WindowInsets, ime: WindowInsets, content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalAppInsets provides app, LocalBarInsets provides bars, LocalImeInsets provides ime, content = content)
    }

    @Test
    fun theLoginCardKeepsClearOfTheTopAndBottomInsets() = runComposeUiTest {
        // Short enough that the form fills the screen and scrolls, so the insets decide where it starts and ends.
        app(400, 420, appInsets = WindowInsets(top = 50.dp, bottom = 48.dp))
        waitUntil { onAllNodes(hasTestTag("login.card")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onNodeWithTag("login.card").getUnclippedBoundsInRoot().top >= 50.dp, "the card starts under the status bar")
        onNodeWithTag("screen.login").performTouchInput { repeat(4) { swipeUp() } }
        val submit = onNodeWithTag("login.submit").getUnclippedBoundsInRoot()
        assertTrue(submit.bottom <= 420.dp - 48.dp, "Sign In ends at ${submit.bottom}, under the navigation bar")
    }

    @Test
    fun theScrimsCoverTheBarsOnlyNotTheCutoutOrTheKeyboard() = runComposeUiTest {
        app(400, 700, appInsets = withKeyboard, ime = WindowInsets(bottom = 300.dp))
        waitUntil { onAllNodes(hasTestTag("login.card")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(30.dp, onNodeWithTag("scrim.top").getUnclippedBoundsInRoot().height)
        assertEquals(48.dp, onNodeWithTag("scrim.bottom").getUnclippedBoundsInRoot().height)
    }

    /** With all that is in it, such as the levels at its sides. */
    @Test
    fun thePlayerKeepsClearOfACutoutAtASide() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        app(900, 400, appInsets = WindowInsets(left = 60.dp))
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("e1")) }
        waitUntil { onAllNodes(hasTestTag("screen.player")).fetchSemanticsNodes().isNotEmpty() }
        val player = onNodeWithTag("screen.player").getUnclippedBoundsInRoot()
        assertEquals(60f, player.left.value, 1f)
        assertEquals(900f, player.right.value, 1f)
    }

    @Test
    fun thePlayersTitleBarSitsBelowTheTopInset() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        app(400, 700)
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("e1")) }
        waitUntil { onAllNodes(hasTestTag("screen.player")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { onAllNodes(hasTestTag("player.close")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onNodeWithTag("player.close").getUnclippedBoundsInRoot().top >= 50.dp, "the title bar is under the status bar or the cutout")
    }

    @Test
    fun onAWideWindowTheBackButtonIsBelowTheStatusBarAndTheScreenUnderItIsNotPaddedAgain() = runComposeUiTest {
        server.json("/Users/u1/Items/m1", """{"Id":"m1","Name":"Test Movie","Type":"Movie","Overview":"A test."}""")
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        app(1000, 700)
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Movie("m1")) }
        waitUntil { onAllNodes(hasText("A test.")).fetchSemanticsNodes().isNotEmpty() }
        val back = onNodeWithTag("nav.back").getUnclippedBoundsInRoot()
        assertTrue(back.top >= 50.dp, "the back button is under the status bar: ${back.top}")
        // The bar above the screen took the top inset, so the screen's own content starts just below it.
        val title = onNodeWithTag("details.title").getUnclippedBoundsInRoot()
        assertTrue(title.top - back.bottom < 30.dp, "the title is ${title.top - back.bottom} below the button: the top inset was applied twice")
    }

    @Test
    fun onAWideWindowTheNameOfASettingsScreenIsBelowTheStatusBarAndItsListRightUnderIt() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        app(1000, 700)
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        for ((route, first) in listOf(Route.Settings to "settings.afterEpisode", Route.AfterEpisodeSetting to "settings.afterEpisode.PlayNext")) {
            runOnIdle { graph.navigator.push(route) }
            val title = onNodeWithTag("screen.title").getUnclippedBoundsInRoot() // the only one
            assertTrue(title.top >= 50.dp, "the name is under the status bar: ${title.top}")
            val gap = onNodeWithTag(first).getUnclippedBoundsInRoot().top - title.bottom
            assertTrue(gap >= 0.dp && gap < 30.dp, "the list starts $gap below the name")
            val back = onNodeWithTag("nav.back").getUnclippedBoundsInRoot()
            assertTrue(back.right <= title.left && back.top < title.bottom && back.bottom > title.top, "$back is not beside $title")
        }
    }

    @Test
    fun onAWideWindowTheOfflineIndicatorTakesTheTopInsetAndHomeUnderItIsNotPaddedAgain() = runComposeUiTest {
        server.json("/Users/u1/Items/Resume", """{"Items":[{"Id":"m1","Name":"Test Movie","Type":"Movie"}],"TotalRecordCount":1}""")
        runBlocking {
            graph.sessionRepository.signIn("http://h", "admin", "admin")
            graph.start()
        }
        app(1000, 700)
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Continue Watching")).fetchSemanticsNodes().isNotEmpty() }
        val online = onNodeWithText("Continue Watching").getUnclippedBoundsInRoot().top
        // Home is loaded and stays on screen when the server goes.
        for (path in listOf("/System/Info/Public", "/UserViews", "/Users/u1/Items/Resume")) server.on(path) { throw java.io.IOException("offline") }
        graph.connectivity.reportFailure()
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Offline mode", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0.dp, onNodeWithTag("offline.region").getUnclippedBoundsInRoot().top) // its background, behind the status bar
        val text = onNodeWithText("Offline mode", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(text.top >= 50.dp, "the text is under the status bar: ${text.top}")
        val moved = onNodeWithText("Continue Watching").getUnclippedBoundsInRoot().top - online
        assertTrue(moved > 0.dp && moved < 50.dp, "Home moved by $moved: the top inset was applied twice")
    }

    @Test
    fun theKeyboardIsNotPaddedTwiceOnLogin() = runComposeUiTest {
        // The keyboard's 300 dp is in the app insets and in the keyboard insets: the screen pads it once, outside its scroll area.
        app(400, 700, appInsets = withKeyboard, ime = WindowInsets(bottom = 300.dp))
        waitUntil { onAllNodes(hasTestTag("login.card")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("screen.login").performTouchInput { repeat(4) { swipeUp() } }
        val submit = onNodeWithTag("login.submit").getUnclippedBoundsInRoot()
        assertTrue(submit.bottom <= 700.dp - 300.dp, "Sign In ends at ${submit.bottom}, under the keyboard")
        assertTrue(submit.bottom >= 700.dp - 300.dp - 24.dp - 40.dp, "Sign In ends at ${submit.bottom}: the keyboard's room was counted twice")
    }
}

package dev.jellyfinrust.client.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.ui.components.LocalAppInsets
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

/** The app's sidebar and drawer with more libraries than fit. A density of 1, so a pixel is a dp. */
@OptIn(ExperimentalTestApi::class)
class SidebarManyLibrariesUiTest {
    private val names = List(20) { if (it % 3 == 0) "Library $it with a name that is much too long for the sidebar" else "Library $it" }
    private val server = MockServer().apply {
        publicInfo(); auth()
        json(
            "/UserViews",
            names.mapIndexed { i, name -> """{"Id":"l$i","Name":"$name","Type":"CollectionFolder","CollectionType":"movies"}""" }
                .joinToString(",", """{"Items":[""", """],"TotalRecordCount":20}"""),
        )
        json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
        json("/Users/u1/Items/Latest", "[]")
    }
    private val graph = runBlocking {
        AppGraph.create(FakePlatformServices(), CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
    }
    private val libraries = names.map { "nav.library.$it" }
    private val entries = listOf("nav.home") + libraries + listOf("nav.downloads", "nav.settings", "nav.signOut")

    @AfterTest
    fun resetLoader() = coil3.SingletonImageLoader.reset()

    private data class Window(val width: Int, val height: Int, val fontScale: Float = 1f) {
        val compact get() = width < 600
    }

    private val top = 24
    private val bottom = 48

    private fun ComposeUiTest.open(window: Window) {
        graph.sidebarLibraries.start(CoroutineScope(SupervisorJob() + Dispatchers.Default)) // the graph's own start() is not run in tests
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent {
            CompositionLocalProvider(
                LocalAppInsets provides WindowInsets(top = top, bottom = bottom),
                LocalDensity provides Density(1f, window.fontScale),
            ) { Box(Modifier.requiredSize(window.width.dp, window.height.dp)) { App(graph) } }
        }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        if (window.compact) openDrawer()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(libraries.last())).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun ComposeUiTest.openDrawer() {
        onNodeWithTag("nav.menu").performClick()
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("nav.home").assertExists()
    }

    /** What is on screen of the entry, without what a scrolling list cuts off. */
    private fun ComposeUiTest.visible(tag: String): Rect = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /** [visible] of every entry, all found by one look at the screen: a lookup each takes long with two dozen of them. */
    private fun ComposeUiTest.visibleEntries(): Map<String, Rect> {
        val nodes = onAllNodes(SemanticsMatcher("a sidebar entry") { it.config.getOrNull(SemanticsProperties.TestTag) in entries }).fetchSemanticsNodes()
        val tags = nodes.map { it.config[SemanticsProperties.TestTag] }
        assertEquals(entries.sorted(), tags.sorted()) // each is there, once
        return tags.zip(nodes.map { it.boundsInRoot }).toMap()
    }

    /** Scrolls to the entry, unless it is outside the part that scrolls. */
    private fun ComposeUiTest.reveal(tag: String) = onNodeWithTag(tag).also {
        if (onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) it.performScrollTo()
        it.assertIsDisplayed()
    }

    private fun everyEntryIsReachedWhole(window: Window) = runComposeUiTest {
        open(window)
        val whole = onNodeWithTag("nav.home").fetchSemanticsNode().size.height
        val rootTop = visible("sidebar").top
        for (tag in entries) {
            reveal(tag)
            val spot = visible(tag)
            assertEquals(whole.toFloat(), spot.height, 1f, "$tag is squeezed or cut off")
            assertTrue(spot.top >= rootTop && spot.bottom <= rootTop + window.height - bottom, "$tag at $spot is under a bar")
            // Nothing on screen covers anything else, wherever the list is scrolled to.
            val shown = visibleEntries().toList().filter { it.second.height > 0 }.sortedBy { it.second.top }
            shown.zipWithNext { (a, first), (b, second) -> assertTrue(first.bottom <= second.top + 0.5f, "$a and $b overlap: $first, $second") }
        }
    }

    @Test fun inTheDrawer() = everyEntryIsReachedWhole(Window(400, 700))
    @Test fun inTheDrawerOfALowWindow() = everyEntryIsReachedWhole(Window(400, 330))
    @Test fun inTheDrawerWithLargeText() = everyEntryIsReachedWhole(Window(400, 700, 2f))
    @Test fun inTheDrawerOfALowWindowWithLargeText() = everyEntryIsReachedWhole(Window(400, 330, 2f))
    @Test fun inTheSidebar() = everyEntryIsReachedWhole(Window(1000, 700))
    @Test fun inTheSidebarOfALowWindow() = everyEntryIsReachedWhole(Window(1000, 330))
    @Test fun inTheSidebarWithLargeText() = everyEntryIsReachedWhole(Window(1000, 700, 2f))
    @Test fun inTheSidebarOfALowWindowWithLargeText() = everyEntryIsReachedWhole(Window(1000, 330, 2f))

    /** The least height at which only the libraries scroll, plus the bars and the sidebar's own margin: they have the least room there. */
    private fun justHighEnough(fontScale: Float) = (270 * fontScale).toInt() + 1 + top + bottom + 24

    @Test fun whereTheLibrariesHaveTheLeastRoom() = everyEntryIsReachedWhole(Window(1000, justHighEnough(1f)))
    @Test fun whereTheLibrariesHaveTheLeastRoomWithLargerText() = everyEntryIsReachedWhole(Window(1000, justHighEnough(1.3f), 1.3f))
    @Test fun whereTheLibrariesHaveTheLeastRoomWithLargeText() = everyEntryIsReachedWhole(Window(1000, justHighEnough(2f), 2f))

    private fun longNamesAreCutOnOneLine(window: Window) = runComposeUiTest {
        open(window)
        for (name in names) {
            val results = mutableListOf<TextLayoutResult>()
            onNode(hasText(name) and hasAnyAncestor(hasTestTag("nav.library.$name")), useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
            assertEquals(1, results.single().lineCount, name)
            if (name.length > 20) assertTrue(results.single().isLineEllipsized(0), "$name is not cut")
        }
    }

    @Test fun longNamesInTheDrawer() = longNamesAreCutOnOneLine(Window(400, 700))
    @Test fun longNamesInTheSidebar() = longNamesAreCutOnOneLine(Window(1000, 700))

    @Test
    fun inAWindowOfNormalHeightSettingsAndSignOutStayInPlaceUnderTheScrollingLibraries() = runComposeUiTest {
        open(Window(1000, 700))
        val before = listOf("nav.home", "nav.downloads", "nav.settings", "nav.signOut").associateWith { visible(it) }
        reveal(libraries.last())
        assertEquals(before, before.keys.associateWith { visible(it) })
    }

    private fun theSidebarStaysWhereItIsWhileSettingsOpen(window: Window) = runComposeUiTest {
        open(window)
        reveal(libraries.last())
        reveal("nav.settings")
        fun places() = visibleEntries()
        val before = places()
        onNodeWithTag("nav.settings").performClick()
        onNodeWithTag("screen.settings").assertExists()
        onNodeWithTag("nav.settings").assertIsSelected()
        onNodeWithTag("nav.home").assertIsNotSelected()
        assertEquals(before, places())
        onNodeWithTag("settings.afterEpisode").performClick()
        onNodeWithTag("screen.settings.afterEpisode").assertExists()
        onNodeWithTag("nav.settings").assertIsSelected()
        assertEquals(before, places())
        onNodeWithContentDescription("Back").performClick()
        onNodeWithTag("screen.settings").assertExists()
        assertEquals(before, places())
    }

    @Test fun theSidebarKeepsItsScrollFromTheListToTheDetailsAndBack() = theSidebarStaysWhereItIsWhileSettingsOpen(Window(1000, 700))
    @Test fun aLowSidebarKeepsItsScrollFromTheListToTheDetailsAndBack() = theSidebarStaysWhereItIsWhileSettingsOpen(Window(1000, 330))

    @Test
    fun settingsOpenFromTheEndOfTheDrawerWhichOpensAtTheTopAgain() = runComposeUiTest {
        open(Window(400, 330)) // low, so the whole drawer scrolls
        val home = visible("nav.home")
        reveal("nav.signOut")
        reveal("nav.settings").performClick()
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("sidebar").assertDoesNotExist()
        onNodeWithTag("screen.settings").assertExists()
        openDrawer()
        assertEquals(home, visible("nav.home"))
        reveal("nav.settings").assertIsSelected()
    }

    private fun theFocusBringsEntriesIntoView(window: Window) = runComposeUiTest {
        open(window)
        onNodeWithTag("nav.home").requestFocus()
        val whole = visible("nav.home").height
        for (tag in entries.drop(1)) {
            onRoot().performKeyInput { pressKey(Key.Tab) }
            onNodeWithTag(tag).assertIsFocused()
            assertEquals(whole, visible(tag).height, 1f, "$tag has the focus but is not in view")
        }
    }

    @Test fun tabbingThroughTheDrawerScrollsIt() = theFocusBringsEntriesIntoView(Window(400, 700))
    @Test fun tabbingThroughTheSidebarScrollsIt() = theFocusBringsEntriesIntoView(Window(1000, 700))
    @Test fun tabbingThroughALowSidebarScrollsIt() = theFocusBringsEntriesIntoView(Window(1000, 330))
}

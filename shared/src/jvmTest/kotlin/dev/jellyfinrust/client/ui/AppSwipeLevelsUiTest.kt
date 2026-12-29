package dev.jellyfinrust.client.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.platform.ScreenBrightness
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.ui.navigation.Route
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

/** The app hands the platform's levels to its player (the swipes themselves: LevelSwipesUiTest). */
@OptIn(ExperimentalTestApi::class)
class AppSwipeLevelsUiTest {
    private val server = MockServer().apply {
        publicInfo(); auth()
        json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
    }
    private var resets = 0
    private var sets = 0
    private val player = FakeVideoPlayer()
    private val brightness = object : ScreenBrightness {
        override fun get() = 0.5f
        override fun set(level: Float) = level.also { sets++ }
        override fun reset() { resets++ }
    }
    private val graph = runBlocking {
        val platform = FakePlatformServices(player = player, swipeLevels = SwipeLevels(brightness, deviceVolume = null))
        AppGraph.create(platform, CoroutineScope(SupervisorJob() + Dispatchers.Default), createHttpClient(server.engine))
    }

    @AfterTest
    fun resetLoader() = coil3.SingletonImageLoader.reset()

    @Test
    fun leavingThePlayerGivesThePlatformsBrightnessBack() = runComposeUiTest {
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("m1")) }
        waitUntil { onAllNodes(hasTestTag("screen.player")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, resets)
        runOnIdle { graph.navigator.pop() }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        assertEquals(1, resets)
    }

    @Test
    fun theChoiceToBeAskedAndTheSwipesWorkInTheSamePlayer() = runComposeUiTest {
        fun episode(n: Int) = """{"Id":"e$n","Name":"Episode $n","Type":"Episode","SeriesId":"s1","IndexNumber":$n,"ParentIndexNumber":1}"""
        server.json("/Users/u1/Items/e1", episode(1))
        server.json("/Shows/s1/Episodes", """{"Items":[${episode(1)},${episode(2)}],"TotalRecordCount":2}""")
        runBlocking { graph.sessionRepository.signIn("http://h", "admin", "admin") }
        graph.settings.afterEpisode.set(AfterEpisode.Ask)
        setContent { App(graph) }
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { graph.navigator.push(Route.Player("e1")) }
        waitUntil { player.opened != null }
        player.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 59_000, durationMs = 60_000)
        waitForIdle()
        onNodeWithTag("screen.player").performTouchInput {
            down(Offset(width * 0.25f, height * 0.5f))
            repeat(10) { moveBy(Offset(0f, -height * 0.02f)) }
            up()
        }
        assertTrue(sets > 0)
        assertEquals(0, resets)
        player.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 60_000, durationMs = 60_000)
        waitUntil { onAllNodes(hasTestTag("nextQuestion.exit")).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        assertEquals(1, resets)
        onNodeWithTag("nextQuestion.exit").performClick()
        waitUntil { onAllNodes(hasTestTag("screen.home")).fetchSemanticsNodes().isNotEmpty() }
    }
}

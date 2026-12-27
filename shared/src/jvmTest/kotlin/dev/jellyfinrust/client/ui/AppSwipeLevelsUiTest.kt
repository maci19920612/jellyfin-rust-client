package dev.jellyfinrust.client.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.platform.ScreenBrightness
import dev.jellyfinrust.client.platform.SwipeLevels
import dev.jellyfinrust.client.testing.FakePlatformServices
import dev.jellyfinrust.client.testing.MockServer
import dev.jellyfinrust.client.ui.navigation.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The app hands the platform's levels to its player (the swipes themselves: LevelSwipesUiTest). */
@OptIn(ExperimentalTestApi::class)
class AppSwipeLevelsUiTest {
    private val server = MockServer().apply {
        publicInfo(); auth()
        json("/UserViews", """{"Items":[],"TotalRecordCount":0}""")
        json("/Users/u1/Items/Resume", """{"Items":[],"TotalRecordCount":0}""")
    }
    private var resets = 0
    private val brightness = object : ScreenBrightness {
        override fun get() = 0.5f
        override fun set(level: Float) = level
        override fun reset() { resets++ }
    }
    private val graph = runBlocking {
        val platform = FakePlatformServices(swipeLevels = SwipeLevels(brightness, deviceVolume = null))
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
}

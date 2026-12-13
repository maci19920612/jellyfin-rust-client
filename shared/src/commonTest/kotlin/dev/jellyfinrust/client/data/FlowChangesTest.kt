package dev.jellyfinrust.client.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class FlowChangesTest {
    @Test
    fun changeBeforeCollectingIsStillSeen() = runTest {
        val state = MutableStateFlow("signed out")
        val changes = state.changesFrom(state.value)
        state.value = "signed in" // before anyone collects
        assertEquals("signed in", changes.first())
    }

    @Test
    fun theStartingValueIsNotAChange() = runTest {
        val state = MutableStateFlow(1)
        val seen = mutableListOf<Int>()
        val job = launch { state.changesFrom(1).take(2).toList(seen) }
        runCurrent()
        state.value = 2
        runCurrent()
        state.value = 3
        runCurrent()
        job.join()
        assertEquals(listOf(2, 3), seen)
    }
}

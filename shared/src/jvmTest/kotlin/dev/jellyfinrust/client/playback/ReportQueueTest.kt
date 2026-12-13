package dev.jellyfinrust.client.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class ReportQueueTest {
    @Test
    fun aWaitingProgressIsReplacedByTheNewerOne() = runTest {
        val queue = ReportQueue(backgroundScope)
        val ran = mutableListOf<String>()
        val slowNetwork = CompletableDeferred<Unit>()
        queue.enqueue("p1") { slowNetwork.await(); ran += "start" }
        repeat(40) { n -> queue.enqueue("p1", replaceable = true) { ran += "progress $n" } }
        runCurrent()
        slowNetwork.complete(Unit)
        queue.flush()
        assertEquals(listOf("start", "progress 39"), ran)
    }

    @Test
    fun theStopTakesTheWaitingProgressPlaceAndIsNeverReplaced() = runTest {
        val queue = ReportQueue(backgroundScope)
        val ran = mutableListOf<String>()
        val slowNetwork = CompletableDeferred<Unit>()
        queue.enqueue("p1") { slowNetwork.await(); ran += "start" }
        queue.enqueue("p1", replaceable = true) { ran += "progress" }
        queue.enqueue("p1") { ran += "stop" }
        queue.enqueue("p1", replaceable = true) { ran += "late progress" } // can't replace the stop
        runCurrent()
        slowNetwork.complete(Unit)
        queue.flush()
        assertEquals(listOf("start", "stop", "late progress"), ran)
    }

    @Test
    fun anotherPlaybackIsNeverReplaced() = runTest {
        val queue = ReportQueue(backgroundScope)
        val ran = mutableListOf<String>()
        val slowNetwork = CompletableDeferred<Unit>()
        queue.enqueue("p1") { slowNetwork.await(); ran += "start 1" }
        queue.enqueue("p1", replaceable = true) { ran += "progress 1" }
        queue.enqueue("p2", replaceable = true) { ran += "progress 2" }
        runCurrent()
        slowNetwork.complete(Unit)
        queue.flush()
        assertEquals(listOf("start 1", "progress 1", "progress 2"), ran)
    }

    @Test
    fun aProgressAlreadyRunningIsntReplaced() = runTest {
        val queue = ReportQueue(backgroundScope)
        val ran = mutableListOf<String>()
        val inFlight = CompletableDeferred<Unit>()
        queue.enqueue("p1", replaceable = true) { inFlight.await(); ran += "progress 1" }
        runCurrent() // it has started
        queue.enqueue("p1", replaceable = true) { ran += "progress 2" }
        inFlight.complete(Unit)
        queue.flush()
        assertEquals(listOf("progress 1", "progress 2"), ran)
    }
}

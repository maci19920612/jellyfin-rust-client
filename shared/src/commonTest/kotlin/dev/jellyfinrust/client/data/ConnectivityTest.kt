package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectivityTest {
    @Test
    fun startsUnknownThenOnline() = runTest {
        val c = Connectivity(backgroundScope, probe = { true })
        assertEquals(ConnectionState.Unknown, c.state.value)
        c.start()
        runCurrent()
        assertEquals(ConnectionState.Online, c.state.value)
    }

    @Test
    fun nothingToProbeStaysUnknownAndDoesNotPoll() = runTest {
        var calls = 0
        val c = Connectivity(backgroundScope, probe = { calls++; null })
        c.start()
        runCurrent()
        advanceTimeBy(90_000)
        assertEquals(ConnectionState.Unknown, c.state.value)
        assertEquals(1, calls)
    }

    @Test
    fun offlineProbesEvery30s() = runTest {
        var calls = 0
        val c = Connectivity(backgroundScope, probe = { calls++; false })
        c.start()
        advanceTimeBy(65_000)
        runCurrent()
        assertEquals(3, calls)
        assertEquals(ConnectionState.Offline, c.state.value)
    }

    @Test
    fun probeExceptionCountsAsOffline() = runTest {
        val c = Connectivity(backgroundScope, probe = { throw IOException("down") })
        c.start()
        runCurrent()
        assertEquals(ConnectionState.Offline, c.state.value)
    }

    @Test
    fun failureTriggersProbe() = runTest {
        var calls = 0
        val c = Connectivity(backgroundScope, probe = { calls++; true })
        c.start()
        runCurrent()
        c.reportFailure()
        runCurrent()
        assertEquals(2, calls)
    }

    @Test
    fun guardReportsNetworkErrors() = runTest {
        var calls = 0
        var up = true
        val c = Connectivity(backgroundScope, probe = { calls++; up })
        c.start()
        runCurrent()
        up = false
        assertFailsWith<ApiException.Network> { c.guard { throw ApiException.Network(IOException("x")) } }
        runCurrent()
        assertEquals(2, calls)
        assertEquals(ConnectionState.Offline, c.state.value)
    }

    @Test
    fun guardReProbesWhenAProxySaysTheServerIsDown() = runTest {
        // nginx (502-504) and Cloudflare (520-524, 530) answer for an origin that is down.
        for (status in listOf(502, 503, 504, 520, 521, 522, 523, 524, 530)) {
            var calls = 0
            var up = true
            val c = Connectivity(backgroundScope, probe = { calls++; up })
            c.start()
            runCurrent()
            up = false
            assertFailsWith<ApiException.Http> { c.guard { throw ApiException.Http(status) } }
            runCurrent()
            assertEquals(2, calls, "status $status")
            assertEquals(ConnectionState.Offline, c.state.value, "status $status")
        }
    }

    @Test
    fun aServerErrorFromAHealthyServerStaysOnline() = runTest {
        var calls = 0
        val c = Connectivity(backgroundScope, probe = { calls++; true })
        c.start()
        runCurrent()
        assertFailsWith<ApiException.Http> { c.guard { throw ApiException.Http(500) } }
        runCurrent()
        assertEquals(2, calls) // the probe decides, and the server answers it
        assertEquals(ConnectionState.Online, c.state.value)
    }

    @Test
    fun guardDoesNotProbeOnClientErrors() = runTest {
        var calls = 0
        val c = Connectivity(backgroundScope, probe = { calls++; true })
        c.start()
        runCurrent()
        for (status in listOf(400, 403, 404, 409)) {
            assertFailsWith<ApiException.Http> { c.guard { throw ApiException.Http(status) } }
        }
        runCurrent()
        assertEquals(1, calls)
    }

    @Test
    fun recoversWhenServerComesBack() = runTest {
        var up = false
        val c = Connectivity(backgroundScope, probe = { up })
        c.start()
        runCurrent()
        assertEquals(ConnectionState.Offline, c.state.value)
        up = true
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(ConnectionState.Online, c.state.value)
    }

    @Test
    fun aCheckFindsTheServerBackWithoutWaitingForTheNextRetry() = runTest {
        var up = false
        val c = Connectivity(backgroundScope, probe = { up })
        c.start()
        runCurrent()
        assertEquals(ConnectionState.Offline, c.state.value)
        up = true
        assertEquals(true, c.check())
        assertEquals(ConnectionState.Online, c.state.value)
        assertEquals(0, currentTime)
    }

    @Test
    fun aCheckOfAServerThatNeverAnswersEnds() = runTest {
        var hangs = false
        val c = Connectivity(backgroundScope, probe = { if (hangs) awaitCancellation() else true })
        c.start()
        runCurrent()
        hangs = true
        assertEquals(false, c.check())
        assertEquals(10_000, currentTime)
        assertEquals(ConnectionState.Offline, c.state.value)
    }

    @Test
    fun aFailedCheckOfAServerThoughtOnlineStartsTheRetries() = runTest {
        var up = true
        val c = Connectivity(backgroundScope, probe = { up })
        c.start()
        runCurrent()
        up = false
        assertEquals(false, c.check())
        up = true
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(ConnectionState.Online, c.state.value)
    }

    @Test
    fun aProbeHungOnADeadConnectionDoesNotTakeBackALaterAnswer() = runTest {
        val dead = CompletableDeferred<Unit>()
        var calls = 0
        val c = Connectivity(backgroundScope, probe = { if (++calls == 1) { dead.await(); false } else true })
        c.start()
        runCurrent() // the first probe hangs
        assertEquals(true, c.check())
        dead.complete(Unit)
        runCurrent()
        assertEquals(ConnectionState.Online, c.state.value)
    }

    @Test
    fun aCheckWithNothingToProbeStaysUnknown() = runTest {
        val c = Connectivity(backgroundScope, probe = { null })
        c.start()
        assertEquals(true, c.check())
        assertEquals(ConnectionState.Unknown, c.state.value)
    }

    @Test
    fun aProbeThatFailsWhileAnAnswerComesInIsMadeAgain() = runTest {
        val probed = CompletableDeferred<Unit>()
        var calls = 0
        val c = Connectivity(backgroundScope, probe = { if (++calls == 1) probed.await(); false })
        c.start()
        runCurrent()
        c.guard { } // answered just before the server went away
        probed.complete(Unit)
        runCurrent()
        assertEquals(2, calls)
        assertEquals(ConnectionState.Offline, c.state.value)
    }

    @Test
    fun aHangingCheckDoesNotTakeBackWhatTheRetryFoundMeanwhile() = runTest {
        var hangNext = false
        var up = false
        val c = Connectivity(backgroundScope, probe = { if (hangNext) { hangNext = false; awaitCancellation() } else up })
        c.start()
        advanceTimeBy(25_000)
        assertEquals(ConnectionState.Offline, c.state.value)
        up = true
        hangNext = true
        assertEquals(true, c.check()) // the retry at 30 s is answered, this one never
        assertEquals(ConnectionState.Online, c.state.value)
    }

    @Test
    fun aProbeThatHungOnTheDeadConnectionDoesNotUndoALaterSuccess() = runTest {
        var calls = 0
        val c = Connectivity(backgroundScope, probe = {
            calls++
            if (calls == 1) { delay(10_000); false } else true
        })
        val seen = mutableListOf<ConnectionState>()
        backgroundScope.launch { c.state.collect { seen += it } }
        c.start()
        advanceTimeBy(5_000)
        c.guard { } // the network is back, and a call gets through
        advanceTimeBy(5_001) // the first probe gives up only now
        runCurrent()
        assertEquals(2, calls) // asked again at once
        assertEquals(listOf(ConnectionState.Unknown, ConnectionState.Online), seen)
    }

    @Test
    fun aServerThatGoesRightAfterAnAnswerIsStillNoticed() = runTest {
        val c = Connectivity(backgroundScope, probe = { delay(1_000); false })
        c.start()
        advanceTimeBy(500)
        c.guard { }
        advanceTimeBy(1_501) // the first probe is out of date; the next one has no success to doubt it
        runCurrent()
        assertEquals(ConnectionState.Offline, c.state.value)
    }
}

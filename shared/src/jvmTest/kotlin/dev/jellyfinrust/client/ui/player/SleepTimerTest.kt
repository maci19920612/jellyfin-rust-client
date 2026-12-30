package dev.jellyfinrust.client.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerTest {
    private val expired = mutableListOf<Long>()
    private val late = mutableListOf<Boolean>()

    private fun kotlinx.coroutines.test.TestScope.timer(): SleepTimer =
        SleepTimer(CoroutineScope(StandardTestDispatcher(testScheduler) + kotlinx.coroutines.Job(backgroundScope.coroutineContext[kotlinx.coroutines.Job])), { testScheduler.currentTime }) {
            expired += testScheduler.currentTime
            late += it
        }

    @Test
    fun expiresOnceAfterTheDuration() = runTest {
        val t = timer()
        t.start(30_000)
        assertEquals(30_000L, t.deadlineMs.value)
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(emptyList(), expired)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(30_000L), expired)
        assertEquals(listOf(false), late)
        assertNull(t.deadlineMs.value)
        advanceTimeBy(100_000)
        assertEquals(1, expired.size)
    }

    @Test
    fun cancelStopsIt() = runTest {
        val t = timer()
        t.start(30_000)
        advanceTimeBy(10_000)
        t.cancel()
        assertNull(t.deadlineMs.value)
        advanceTimeBy(100_000)
        runCurrent()
        assertEquals(emptyList(), expired)
    }

    @Test
    fun settingAgainReplacesTheDeadline() = runTest {
        val t = timer()
        t.start(30_000)
        advanceTimeBy(20_000)
        t.start(60_000)
        assertEquals(80_000L, t.deadlineMs.value)
        advanceTimeBy(40_000) // the first deadline passes
        runCurrent()
        assertEquals(emptyList(), expired)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(80_000L), expired)
    }

    @Test
    fun aClockThatJumpsAheadExpiresIt() = runTest {
        // The device slept: the wall clock moved on while delay() did not.
        var skew = 0L
        val t = SleepTimer(CoroutineScope(StandardTestDispatcher(testScheduler) + kotlinx.coroutines.Job(backgroundScope.coroutineContext[kotlinx.coroutines.Job])), { testScheduler.currentTime + skew }) {
            expired += testScheduler.currentTime
            late += it
        }
        t.start(3_600_000)
        runCurrent()
        skew = 3_600_000
        // delay() would still wait an hour; the timer looks at the clock again after one step.
        advanceTimeBy(SleepTimer.CHECK_MS)
        runCurrent()
        assertEquals(1, expired.size)
        assert(testScheduler.currentTime <= SleepTimer.CHECK_MS)
        assertEquals(listOf(false), late) // by no more than a step
    }

    @Test
    fun itSaysWhenItWasNoticedMoreThanAStepLate() = runTest {
        var skew = 0L
        val t = SleepTimer(CoroutineScope(StandardTestDispatcher(testScheduler) + kotlinx.coroutines.Job(backgroundScope.coroutineContext[kotlinx.coroutines.Job])), { testScheduler.currentTime + skew }) { late += it }
        for ((slept, expected) in listOf(60_000L to false, 60_001L to true)) {
            late.clear()
            t.start(60_000)
            runCurrent()
            skew += slept // and one step is waited after it
            advanceTimeBy(SleepTimer.CHECK_MS)
            runCurrent()
            assertEquals(listOf(expected), late)
        }
    }
}

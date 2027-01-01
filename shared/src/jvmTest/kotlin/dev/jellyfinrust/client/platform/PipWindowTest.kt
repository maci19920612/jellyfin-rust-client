package dev.jellyfinrust.client.platform

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PipWindowTest {
    private var closed = 0
    private val host = MutablePlaybackHost(supportsSoundOnly = true, supportsPictureInPicture = true)

    init {
        host.attach(object : PlaybackHostListener {
            override fun onAppVisible(visible: Boolean) = Unit
            override fun onPipPlayPause() = Unit
            override fun onPipClosed() {
                closed++
            }
        })
    }

    private fun TestScope.openWindow() = PipWindow(host, this).apply {
        onModeChanged(inPip = true, started = true)
        assertTrue(host.inPip.value)
    }

    @Test
    fun aClosedWindowIsToldOnce() = runTest {
        val window = openWindow()
        window.onModeChanged(inPip = false, started = false)
        advanceTimeBy(2_000)
        assertEquals(1, closed)
        window.onDisposed(remade = false)
        advanceTimeBy(2_000)
        assertEquals(1, closed)
    }

    @Test
    fun aWindowWhoseActivityGoesIsClosedAtOnce() = runTest {
        val window = openWindow()
        window.onModeChanged(inPip = false, started = false)
        window.onDisposed(remade = false)
        assertEquals(1, closed)
    }

    @Test
    fun openedAgainIsNotClosed() = runTest {
        val window = openWindow()
        window.onModeChanged(inPip = false, started = true)
        advanceTimeBy(2_000)
        assertEquals(0, closed)
        assertFalse(host.inPip.value)
    }

    @Test
    fun openedAgainFromTheLockScreenIsNotClosed() = runTest {
        // The screen was off, so the activity is stopped: Android says that the window is gone before it starts the activity.
        val window = openWindow()
        window.onModeChanged(inPip = false, started = false)
        advanceTimeBy(300)
        window.onStarted(inPip = false)
        advanceTimeBy(2_000)
        assertEquals(0, closed)
    }

    @Test
    fun anActivityMadeAgainIsNotClosedAndKnowsItsWindow() = runTest {
        val window = openWindow()
        window.onModeChanged(inPip = false, started = false)
        window.onDisposed(remade = true)
        PipWindow(host, this).onStarted(inPip = true)
        advanceTimeBy(2_000)
        assertEquals(0, closed)
        assertTrue(host.inPip.value)
    }

    @Test
    fun anActivityThatFinishesInTheWindowLeavesNoneBehind() = runTest {
        openWindow().onDisposed(remade = false) // Android tells nothing of the window then
        assertFalse(host.inPip.value)
    }

    @Test
    fun theTimeForAReportEndsWithTheLastReport() {
        val told = mutableListOf<Boolean>()
        val host = MutablePlaybackHost(supportsSoundOnly = true, supportsPictureInPicture = false, onReportPending = { told += it })
        host.setReportPending(true)
        host.setReportPending(true) // left again before the first report is sent
        host.setReportPending(false)
        assertEquals(listOf(true, true), told)
        host.setReportPending(false)
        assertEquals(listOf(true, true, false), told)
    }
}

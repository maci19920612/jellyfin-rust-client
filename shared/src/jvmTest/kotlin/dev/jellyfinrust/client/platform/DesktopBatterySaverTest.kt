package dev.jellyfinrust.client.platform

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopBatterySaverTest {
    @Test
    fun followsTheSystemWhileTheAppRuns() = runTest {
        var on = true
        val state = batterySaverState(backgroundScope, StandardTestDispatcher(testScheduler)) { on }
        runCurrent()
        assertTrue(state.value)
        on = false
        advanceTimeBy(BATTERY_SAVER_CHECK_MS + 1)
        assertFalse(state.value)
    }

    @Test
    fun aSystemThatCannotTellIsNotSavingAndIsAskedAgain() = runTest {
        var asked = 0
        val state = batterySaverState(backgroundScope, StandardTestDispatcher(testScheduler)) {
            when (asked++) {
                0 -> throw UnsatisfiedLinkError("no such function")
                1 -> throw java.io.IOException("unreadable")
                else -> true
            }
        }
        runCurrent()
        assertFalse(state.value)
        advanceTimeBy(BATTERY_SAVER_CHECK_MS + 1)
        assertFalse(state.value)
        advanceTimeBy(BATTERY_SAVER_CHECK_MS)
        assertTrue(state.value)
    }

    @Test
    fun readsWindowsPowerStatus() {
        assertTrue(windowsSavesBattery(byteArrayOf(0, 1, 50, 1, 0, 0, 0, 0, 0, 0, 0, 0)))
        assertFalse(windowsSavesBattery(byteArrayOf(1, 1, 50, 0, 0, 0, 0, 0, 0, 0, 0, 0)))
    }

    @Test
    fun readsTheLinuxPowerProfile() {
        val file = createTempFile().toFile()
        try {
            file.writeText("low-power\n")
            assertTrue(linuxLowPowerProfile(file))
            file.writeText("balanced\n")
            assertFalse(linuxLowPowerProfile(file))
        } finally {
            file.delete()
        }
        assertFalse(linuxLowPowerProfile(File("/no/such/profile")))
    }

    /** On a Mac the answer is the one that `pmset` gives for the power source in use. */
    @Test
    fun readsMacosLowPowerMode() {
        if (detectDesktopOs(System.getProperty("os.name")) != DesktopOs.MacOs) return
        val pmset = ProcessBuilder("pmset", "-g").start()
        val answer = pmset.inputStream.bufferedReader().readText()
        pmset.waitFor(5, TimeUnit.SECONDS)
        val expected = Regex("lowpowermode\\s+(\\d)").find(answer)?.groupValues?.get(1) ?: return
        assertEquals(expected == "1", readBatterySaver())
    }
}

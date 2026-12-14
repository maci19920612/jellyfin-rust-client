package dev.jellyfinrust.client.platform

import dev.jellyfinrust.client.storage.AppDirs
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopPlatformServicesTest {
    private val platform = DesktopPlatformServices(AppDirs(Path(SystemTemporaryDirectory, "jfr-desktop-test-${System.nanoTime()}")))

    @Test
    fun exitDoesNothingWithoutAHandler() {
        assertFalse(platform.exitApp())
    }

    @Test
    fun exitCallsTheHandler() {
        var calls = 0
        platform.exitHandler = { calls++ }
        assertTrue(platform.exitApp())
        assertEquals(1, calls)
    }

    @Test
    fun aMinuteIsSixtySeconds() {
        assertEquals(60_000L, platform.sleepMinuteMs)
    }
}

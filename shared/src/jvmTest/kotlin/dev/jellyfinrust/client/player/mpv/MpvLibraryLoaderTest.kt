package dev.jellyfinrust.client.player.mpv

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MpvLibraryLoaderTest {
    @Test
    fun fileNamePerOs() {
        assertEquals("libmpv.dylib", MpvLibraryLoader.libraryFileName("Mac OS X"))
        assertEquals("libmpv-2.dll", MpvLibraryLoader.libraryFileName("Windows 11"))
        // Unversioned: the Linux bundle comes from Ubuntu 22.04, whose libmpv is libmpv.so.1.
        assertEquals("libmpv.so", MpvLibraryLoader.libraryFileName("Linux"))
    }

    @Test
    fun missingDirsThrowUnavailable() {
        val empty = Files.createTempDirectory("jfr-mpv-empty").toFile()
        try {
            val error = assertFailsWith<MpvUnavailableException> {
                MpvLibraryLoader.load(listOf("/does/not/exist", empty.absolutePath), "Mac OS X")
            }
            assertTrue("libmpv.dylib" in error.message.orEmpty())
            assertFailsWith<MpvUnavailableException> { MpvLibraryLoader.load(emptyList(), "Linux") }
        } finally {
            empty.delete()
        }
    }

    @Test
    fun searchesResourcesDirFirst() {
        val keys = listOf("compose.application.resources.dir", "jfr.mpv.dir")
        val saved = keys.associateWith { System.getProperty(it) }
        try {
            System.setProperty("compose.application.resources.dir", "/app/resources")
            System.setProperty("jfr.mpv.dir", "/dev/mpv")
            assertEquals(listOf("/app/resources", "/dev/mpv"), MpvLibraryLoader.searchDirs())
            System.clearProperty("compose.application.resources.dir")
            assertEquals(listOf("/dev/mpv"), MpvLibraryLoader.searchDirs())
        } finally {
            saved.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        }
    }

    @Test
    fun numericLocaleCategoryPerOs() {
        assertEquals(4, MpvLibraryLoader.lcNumeric("Mac OS X"))
        assertEquals(1, MpvLibraryLoader.lcNumeric("Linux"))
        assertEquals(null, MpvLibraryLoader.lcNumeric("Windows 11"))
    }
}

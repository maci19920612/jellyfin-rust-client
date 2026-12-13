package dev.jellyfinrust.client.storage

import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AppDirsTest {
    private val dirs = AppDirs(Path("/data"))

    @Test
    fun safeIdAcceptsGuid() {
        assertEquals("a1b2c3d4e5f6", AppDirs.safeId("a1b2c3d4e5f6"))
        assertEquals("1234-abcd", AppDirs.safeId("1234-abcd"))
    }

    @Test
    fun safeIdRejectsTraversal() {
        for (bad in listOf("../x", "a/b", "", "..", "a\\b", "x y")) {
            assertFailsWith<IllegalArgumentException>(bad) { AppDirs.safeId(bad) }
        }
    }

    @Test
    fun safeContainerTakesFirstToken() {
        assertEquals("mov", AppDirs.safeContainer("mov,mp4,m4a"))
        assertEquals("mkv", AppDirs.safeContainer("MKV"))
    }

    @Test
    fun safeContainerFallsBack() {
        assertEquals("bin", AppDirs.safeContainer(null))
        assertEquals("bin", AppDirs.safeContainer(""))
        assertEquals("bin", AppDirs.safeContainer("../"))
    }

    @Test
    fun paths() {
        assertEquals(Path("/data/db/app.db"), dirs.database)
        assertEquals(Path("/data/downloads/i1/media.mkv"), dirs.mediaFile("i1", "mkv"))
        assertEquals(Path("/data/downloads/i1/media.mkv.part"), dirs.partFile("i1", "mkv"))
        assertEquals(Path("/data/downloads/i1/subs/3.srt"), dirs.subtitleFile("i1", 3, "srt"))
        assertEquals(Path("/data/images/i1/primary.jpg"), dirs.imageFile("i1"))
        assertEquals(Path("/data/cache/images"), dirs.imageCache)
    }

    @Test
    fun pathsRejectUnsafeIds() {
        assertFailsWith<IllegalArgumentException> { dirs.mediaFile("../../etc", "mkv") }
        assertFailsWith<IllegalArgumentException> { dirs.imageFile("a/b") }
    }
}

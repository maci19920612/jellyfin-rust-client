package dev.jellyfinrust.client.player.mpv

import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Paths

/** The staged libmpv (`jfr.mpv.dir`, set by Gradle) and the test clip. Tests that need libmpv skip without it. */
object MpvTestSupport {
    fun libraryDirOrSkip(): String {
        val dir = System.getProperty("jfr.mpv.dir")
        val present = dir != null && File(dir, MpvLibraryLoader.libraryFileName(System.getProperty("os.name"))).isFile
        assumeTrue("libmpv isn't staged; run ./gradlew :desktopApp:prepareMpv", present)
        return dir!!
    }

    /** A 2 s, 64×36 H.264 + AAC clip. */
    val clipPath: String by lazy {
        val url = checkNotNull(MpvTestSupport::class.java.getResource("/clip-2s.mp4")) { "clip-2s.mp4 is missing" }
        Paths.get(url.toURI()).toString()
    }
}

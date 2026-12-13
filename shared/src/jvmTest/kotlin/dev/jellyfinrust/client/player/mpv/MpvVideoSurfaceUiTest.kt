package dev.jellyfinrust.client.player.mpv

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.playback.PlaybackSource
import kotlin.test.Test
import kotlin.test.assertTrue

/** The software surface draws mpv's frame. Skipped when libmpv isn't staged. */
@OptIn(ExperimentalTestApi::class)
class MpvVideoSurfaceUiTest {
    @Test
    fun drawsTheVideoFrame() = runComposeUiTest {
        val api = MpvLibraryLoader.load(listOf(MpvTestSupport.libraryDirOrSkip()))
        val player = MpvPlayer(api, mpvOptions() + ("ao" to "null"))
        try {
            player.setPaused(true)
            player.open(PlaybackSource.Local(MpvTestSupport.clipPath), emptyList(), 0)
            setContent { MpvVideoSurface(player, Modifier.size(200.dp, 200.dp).testTag("surface")) }
            waitUntil(timeoutMillis = 6_000) { player.renderer.frames.value > 0 }
            waitForIdle()
            val pixels = onNodeWithTag("surface").captureToImage().toPixelMap()
            val middleRow = (0 until pixels.width).map { pixels[it, pixels.height / 2] }
            assertTrue(middleRow.any { it.red + it.green + it.blue > 0.3f }, "the middle row shows the picture")
            val corner = pixels[2, 2]
            assertTrue(corner.red + corner.green + corner.blue < 0.05f, "the letterbox is black: $corner")
        } finally {
            player.release()
        }
    }

    /** Accessibility hit tests ignore z-order, so a semantics node over the whole picture would take presses meant for the controls. */
    @Test
    fun addsNoAccessibilityNode() = runComposeUiTest {
        val api = MpvLibraryLoader.load(listOf(MpvTestSupport.libraryDirOrSkip()))
        val player = MpvPlayer(api, mpvOptions() + ("ao" to "null"))
        try {
            setContent { MpvVideoSurface(player, Modifier.size(200.dp, 200.dp)) }
            waitForIdle()
            val root = onRoot(useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(root.children.isEmpty(), "the surface added ${root.children.map { it.config }}")
        } finally {
            player.release()
        }
    }
}

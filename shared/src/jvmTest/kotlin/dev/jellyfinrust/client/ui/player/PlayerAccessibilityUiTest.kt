package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** VoiceOver and other assistive tools can find and press every player control over the picture. */
@OptIn(ExperimentalTestApi::class)
class PlayerAccessibilityUiTest {
    private val ui = PlayerUi(
        title = "Test Movie",
        player = PlayerState(
            status = PlayerStatus.Playing, positionMs = 1_000, durationMs = 60_000,
            audioTracks = listOf(Track(1, null, "eng", "aac", selected = true, external = false)),
            subtitleTracks = listOf(Track(1, "English", "eng", "srt", selected = false, external = true)),
        ),
    )
    private val controls = listOf(
        "player.close", "player.playPause", "player.seek", "player.mute", "player.volume",
        "player.audioMenu", "player.subtitleMenu", "player.fullscreen",
    )
    private val actions = mutableListOf<PlayerAction>()

    /** Like the desktop surface: a full-size picture whose background is a semantics node of its own. */
    private fun ComposeUiTest.showWithSurface() = setContent {
        JellyfinTheme {
            PlayerContent(ui, surface = { m -> Canvas(m.background(Color.Black)) {} }, onAction = { actions += it }, onSeek = {})
        }
    }

    /**
     * Compose Desktop's accessibility hit test: from the root, the first child (in traversal order,
     * ignoring what's drawn on top) whose bounds contain the point, all the way down.
     */
    private fun hitTest(node: SemanticsNode, point: Offset): SemanticsNode {
        val children = node.children.sortedBy { it.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f }
        val hit = children.firstOrNull { it.boundsInRoot.contains(point) } ?: return node
        return hitTest(hit, point)
    }

    private fun SemanticsNode.isOrIsInside(target: SemanticsNode): Boolean =
        id == target.id || parent?.isOrIsInside(target) == true

    @Test
    fun anAccessibilityHitTestOnEachControlFindsThatControl() = runComposeUiTest {
        showWithSurface()
        val root = onRoot(useUnmergedTree = true).fetchSemanticsNode()
        for (tag in controls) {
            val control = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            val found = hitTest(root, control.boundsInRoot.center)
            assertTrue(found.isOrIsInside(control), "$tag: the hit test found node ${found.id} (${found.config}) instead")
        }
    }

    @Test
    fun eachButtonPressesThroughItsAccessibilityAction() = runComposeUiTest {
        showWithSurface()
        for (tag in listOf("player.playPause", "player.mute", "player.fullscreen", "player.close")) {
            onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        }
        assertEquals(
            listOf(PlayerAction.TogglePause, PlayerAction.ToggleMute, PlayerAction.ToggleFullscreen, PlayerAction.Close),
            actions,
        )
        onNodeWithTag("player.subtitleMenu").performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag("player.subtitle.off").performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag("player.audioMenu").performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag("player.audio.1").performSemanticsAction(SemanticsActions.OnClick)
    }
}

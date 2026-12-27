package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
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
        "player.audioMenu", "player.subtitleMenu", "player.fullscreen", "player.lock",
    )
    private val actions = mutableListOf<PlayerAction>()

    /** Like the desktop surface: a full-size picture that adds no semantics of its own. */
    private fun ComposeUiTest.showWithSurface() = setContent {
        JellyfinTheme {
            PlayerContent(ui, surface = { m -> Canvas(m) { drawRect(Color.Black) } }, onAction = { actions += it }, onSeek = {})
        }
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = children.flatMap { listOf(it) + it.descendants() }

    private fun SemanticsNode.isAncestorOf(node: SemanticsNode): Boolean =
        node.parent?.let { it.id == id || isAncestorOf(it) } ?: false

    /**
     * Compose Desktop's accessibility hit test (`ComposeAccessible.getAccessibleAt`, on the merged
     * tree) takes the first child in traversal order whose bounds contain the point, ignoring what's
     * drawn on top. So nothing but a control and its ancestors may contain the control's centre; then
     * any order finds the control.
     */
    @Test
    fun nothingButAControlAndItsAncestorsCoversItsCentre() = runComposeUiTest {
        showWithSurface()
        val all = onRoot().fetchSemanticsNode().let { listOf(it) + it.descendants() }
        for (tag in controls) {
            val control = onNodeWithTag(tag).fetchSemanticsNode()
            val centre = control.boundsInRoot.center
            val covering = all.filter { it.id != control.id && !it.isAncestorOf(control) && it.boundsInRoot.contains(centre) }
            assertTrue(covering.isEmpty(), "$tag is covered by ${covering.map { "#${it.id} ${it.boundsInRoot} ${it.config}" }}")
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

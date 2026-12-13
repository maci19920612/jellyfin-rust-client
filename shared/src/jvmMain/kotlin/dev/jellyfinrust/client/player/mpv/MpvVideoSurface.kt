package dev.jellyfinrust.client.player.mpv

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode

/**
 * The picture of an [MpvPlayer]: a black box with the latest frame drawn into the largest centred
 * rect with the video's aspect ratio. Frames are rendered at that rect's pixel size (never larger
 * than the video), so resizing the window keeps the picture sharp without wasting work.
 */
@Composable
fun MpvVideoSurface(player: MpvPlayer, modifier: Modifier = Modifier) {
    val renderer = player.renderer
    val videoSize by remember(player) {
        player.state.map { IntSize(it.videoWidth, it.videoHeight) }.distinctUntilChanged()
    }.collectAsState(IntSize.Zero)
    val frames = renderer.frames.collectAsState()
    var container by remember { mutableStateOf(IntSize.Zero) }
    val fitted = fitInside(container.width, container.height, videoSize.width, videoSize.height)

    SideEffect {
        renderer.setTargetSize(if (fitted.isEmpty) IntSize.Zero else renderSize(fitted.size, videoSize.width, videoSize.height))
    }
    DisposableEffect(renderer) {
        renderer.setVisible(true)
        onDispose { renderer.setVisible(false) }
    }

    // Black is drawn here, not with Modifier.background, which would add a semantics node over the
    // whole picture and take accessibility presses meant for the player controls.
    Canvas(modifier.onSizeChanged { container = it }) {
        drawRect(Color.Black)
        frames.value // redraw on every new frame, without recomposing
        if (fitted.isEmpty) return@Canvas
        val destination = Rect.makeLTRB(fitted.left.toFloat(), fitted.top.toFloat(), fitted.right.toFloat(), fitted.bottom.toFloat())
        renderer.draw { image ->
            drawIntoCanvas { canvas ->
                canvas.skiaCanvas.drawImageRect(
                    image,
                    Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                    destination,
                    SamplingMode.LINEAR,
                    null,
                    true,
                )
            }
        }
    }
}

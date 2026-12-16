@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@file:Suppress("DEPRECATION") // CAEAGLLayer: see MpvGlRenderer.

package dev.jellyfinrust.client.player.mpv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import platform.CoreGraphics.CGRectZero
import platform.CoreGraphics.CGSize
import platform.CoreGraphics.CGSizeEqualToSize
import platform.CoreGraphics.CGSizeMake
import platform.QuartzCore.CAEAGLLayer
import platform.UIKit.UIApplication
import platform.UIKit.UIColor
import platform.UIKit.UIScreen
import platform.UIKit.UIView
import platform.UIKit.UIViewMeta

/** The view mpv draws into; mpv keeps the picture's shape and draws the black bars itself. */
internal class MpvView(private val renderer: MpvGlRenderer) : UIView(frame = CGRectZero.readValue()) {
    companion object : UIViewMeta() {
        override fun layerClass() = CAEAGLLayer
    }

    private var drawnSize: CValue<CGSize>? = null

    init {
        backgroundColor = UIColor.blackColor
        userInteractionEnabled = false
        layer.opaque = true
        contentScaleFactor = UIScreen.mainScreen.nativeScale
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        val size = layer.bounds.useContents { CGSizeMake(size.width, size.height) }
        if (drawnSize?.let { CGSizeEqualToSize(it, size) } == true) return
        drawnSize = if (renderer.setLayer(layer as CAEAGLLayer)) size else null // tried again at the next layout
    }

    fun detach() = renderer.clearLayer(layer as CAEAGLLayer)
}

/** The picture of an [IosMpvPlayer]. The screen stays on while it plays. */
@Composable
fun IosVideoSurface(player: IosMpvPlayer, modifier: Modifier = Modifier) {
    key(player) {
        UIKitView(
            factory = { MpvView(player.renderer) },
            modifier = modifier,
            onRelease = { it.detach() },
            // Touches and accessibility belong to the controls drawn over the picture.
            properties = UIKitInteropProperties(interactionMode = null, isNativeAccessibilityEnabled = false),
        )
    }
    LaunchedEffect(player) {
        player.state.map { it.status == PlayerStatus.Playing || it.status == PlayerStatus.Buffering || it.status == PlayerStatus.Loading }
            .distinctUntilChanged()
            .collect { UIApplication.sharedApplication.idleTimerDisabled = it }
    }
    DisposableEffect(player) {
        onDispose { UIApplication.sharedApplication.idleTimerDisabled = false }
    }
}

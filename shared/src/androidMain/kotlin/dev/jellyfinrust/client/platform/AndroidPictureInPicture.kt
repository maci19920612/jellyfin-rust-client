package dev.jellyfinrust.client.platform

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import dev.jellyfinrust.client.ui.player.pipAspectRatio

/** The broadcast that the play and pause button of the picture in picture window sends. */
const val PIP_PLAY_PAUSE = "dev.jellyfinrust.client.PIP_PLAY_PAUSE"

/** The picture in picture window for [state]: the video's shape and the one button, and whether leaving the app opens it (Android 12 and later). */
fun pipParams(context: Context, state: PipPlayerState, playIcon: Int, pauseIcon: Int): PictureInPictureParams {
    val (width, height) = pipAspectRatio(state.videoWidth, state.videoHeight)
    val label = if (state.isPlaying) "Pause" else "Play"
    val pressed = PendingIntent.getBroadcast(
        context, 0, Intent(PIP_PLAY_PAUSE).setPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val button = RemoteAction(Icon.createWithResource(context, if (state.isPlaying) pauseIcon else playIcon), label, label, pressed)
    val params = PictureInPictureParams.Builder().setAspectRatio(Rational(width, height)).setActions(listOf(button))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setAutoEnterEnabled(state.autoEnterEnabled).setSeamlessResizeEnabled(true)
    return params.build()
}

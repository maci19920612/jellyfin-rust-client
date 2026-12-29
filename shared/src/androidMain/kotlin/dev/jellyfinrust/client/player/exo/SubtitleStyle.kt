package dev.jellyfinrust.client.player.exo

import android.graphics.Color
import android.view.View
import android.view.accessibility.CaptioningManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import dev.jellyfinrust.client.playback.subtitleLook

/**
 * Gives [view] the look of [subtitleLook], or the user's caption style while captions are on in Android's settings, and
 * follows those settings for as long as the view is on screen. Styles inside a subtitle file still go before either.
 */
@OptIn(UnstableApi::class)
internal fun followCaptionStyle(view: SubtitleView) {
    val captions = view.context.getSystemService(CaptioningManager::class.java)
    fun apply() {
        val look = subtitleLook(ownStyle = captions?.isEnabled == true) ?: return view.setUserDefaultStyle()
        view.setStyle(
            CaptionStyleCompat(
                look.text, look.background ?: Color.TRANSPARENT, Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE, look.outline, null, // null: the default typeface
            ),
        )
    }
    val changes = object : CaptioningManager.CaptioningChangeListener() {
        override fun onEnabledChanged(enabled: Boolean) = apply()
        override fun onUserStyleChanged(userStyle: CaptioningManager.CaptionStyle) = apply()
    }
    apply()
    view.addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                captions?.addCaptioningChangeListener(changes)
                apply() // changed while the view was away
            }
            override fun onViewDetachedFromWindow(v: View) { captions?.removeCaptioningChangeListener(changes) }
        },
    )
}

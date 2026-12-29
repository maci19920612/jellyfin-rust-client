package dev.jellyfinrust.client.platform

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.Window
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import kotlin.math.roundToInt

/** The brightness of the app's window, which takes no permission and which the system drops when the app is left. */
internal class AndroidScreenBrightness(private val context: Context, private val window: () -> Window?) : ScreenBrightness {
    /** The window's own, or the system's while it has none. */
    override fun get(): Float {
        val own = window()?.attributes?.screenBrightness ?: BRIGHTNESS_OVERRIDE_NONE
        if (own >= 0) return levelOfBrightness(own)
        return levelOfBrightness(Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
    }

    override fun set(level: Float): Float {
        apply(brightnessOfLevel(level))
        return level
    }

    override fun reset() = apply(BRIGHTNESS_OVERRIDE_NONE)

    private fun apply(brightness: Float) {
        val window = window() ?: return
        if (window.attributes.screenBrightness == brightness) return
        window.attributes = window.attributes.apply { screenBrightness = brightness }
    }
}

/** The device's media volume, set without the system's volume panel. */
internal class AndroidMediaVolume(context: Context) : DeviceLevel {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val steps get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    override fun get(): Float = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / steps

    override fun set(level: Float): Float {
        val step = (level * steps).roundToInt()
        if (step != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
            } catch (_: SecurityException) {
                // Do Not Disturb may forbid it; the answer says that nothing changed.
            }
        }
        return get()
    }
}

package dev.jellyfinrust.client.platform

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** A level of the device, from 0 to 1. For the main thread only. */
interface DeviceLevel {
    fun get(): Float

    /** Changes it, and answers the level it has then: a volume has only a few steps, and the device may refuse. */
    fun set(level: Float): Float
}

/** The screen's brightness while the player is open. */
interface ScreenBrightness : DeviceLevel {
    /** Gives the brightness back to the system. */
    fun reset()
}

/** What a swipe up or down in the player changes. */
class SwipeLevels(
    val brightness: ScreenBrightness,
    /** The device's media volume, or null where an app can't set it: the swipe changes the player's own then. */
    val deviceVolume: DeviceLevel?,
)

/**
 * The brightness of a screen that has a single level for the system and every app (iOS): the
 * system's own is kept to be given back, also while the app is away ([leave] and [comeBack]).
 */
internal class BorrowedBrightness(private val read: () -> Float, private val write: (Float) -> Unit) : ScreenBrightness {
    /** The system's level, null while nothing is borrowed. */
    private var system: Float? = null
    private var chosen = 0f
    private var away = false

    override fun get(): Float = read()

    override fun set(level: Float): Float {
        if (away) return read()
        if (system == null) system = read()
        chosen = level
        write(level)
        return level
    }

    override fun reset() {
        if (!away) system?.let(write)
        system = null
    }

    /** The user leaves the app, or pulls the system's controls over it: they show and change the system's level. */
    fun leave() {
        if (away) return
        away = true
        system?.let(write)
    }

    /** The chosen level again, unless the system's was changed meanwhile: the last choice counts. */
    fun comeBack() {
        if (!away) return
        away = false
        val before = system ?: return
        if (abs(read() - before) < SAME_BRIGHTNESS) write(chosen) else system = null
    }
}

/** Closer levels than this are taken for the same: the screen may round what it is set to. */
private const val SAME_BRIGHTNESS = 0.02f

/**
 * Android's brightness (0 to 1, in proportion to the light) for a level of the slider. The eye tells dark levels apart
 * better than bright ones, so half way up is only about a twelfth of the light. This is the curve of the slider in
 * newer versions of Android (hybrid log-gamma), so on most devices both show about the same level.
 */
internal fun brightnessOfLevel(level: Float): Float {
    val l = level.coerceIn(0f, 1f)
    val light = if (l <= HLG_R) (l / HLG_R) * (l / HLG_R) else exp((l - HLG_C) / HLG_A) + HLG_B
    return (DARKEST + (1 - DARKEST) * light / 12).coerceIn(DARKEST, 1f)
}

/** The level of the slider for one of Android's brightnesses: [brightnessOfLevel] the other way round. */
internal fun levelOfBrightness(brightness: Float): Float {
    val light = 12 * (brightness.coerceIn(DARKEST, 1f) - DARKEST) / (1 - DARKEST)
    return (if (light <= 1) HLG_R * sqrt(light) else HLG_A * ln(light - HLG_B) + HLG_C).coerceIn(0f, 1f)
}

/** The lowest step of Android's setting. Not 0, which turns the screen off on some devices. */
private const val DARKEST = 1f / 255
private const val HLG_R = 0.5f
private const val HLG_A = 0.17883277f
private const val HLG_B = 0.28466892f
private const val HLG_C = 0.55991073f

package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.MediaStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The web client's subtitle preferences: a language (empty for none) and a mode ("Default",
 * "Always", "OnlyForced" or "None"). Without any, subtitles start off.
 */
@Serializable
data class SubtitlePrefs(val language: String = "", val mode: String = "Default")

/** The web starts on the audio stream the file flags as default, else the first. */
fun defaultAudioIndex(streams: List<MediaStream>): Int? {
    val audio = streams.filter { it.type == "Audio" }
    return (audio.firstOrNull { it.isDefault } ?: audio.firstOrNull())?.index
}

/** The subtitle stream to start on, or null for none: the web's `select_default_subtitle`. */
fun defaultSubtitleIndex(streams: List<MediaStream>, prefs: SubtitlePrefs): Int? {
    if (prefs.mode == "None") return null
    val subs = streams.filter { it.type == "Subtitle" }
    if (subs.isEmpty()) return null
    val wanted = languageKeys(prefs.language)
    fun speaks(s: MediaStream) = wanted.isNotEmpty() && languageKeys(s.language).intersect(wanted).isNotEmpty()
    if (prefs.mode == "OnlyForced") {
        return (subs.firstOrNull { it.isForced && speaks(it) } ?: subs.firstOrNull { it.isForced })?.index
    }
    if (prefs.language.isNotEmpty()) {
        (subs.firstOrNull { !it.isForced && speaks(it) } ?: subs.firstOrNull { speaks(it) })?.let { return it.index }
    }
    if (prefs.mode == "Always") return (subs.firstOrNull { it.isDefault } ?: subs.firstOrNull())?.index
    return null
}

/**
 * The preferences out of the web's display preferences (`CustomPrefs`): its plain keys, which win,
 * else the same fields in its own JSON blob.
 */
fun subtitlePrefsOf(customPrefs: Map<String, String>): SubtitlePrefs {
    val blob = customPrefs["jfUserPreferencesJson"]?.let {
        try {
            Json.parseToJsonElement(it).jsonObject
        } catch (_: Exception) {
            null
        }
    }
    fun fromBlob(key: String) = (blob?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    return SubtitlePrefs(
        language = customPrefs["subtitleLanguagePreference"] ?: fromBlob("subtitle_language") ?: "",
        mode = customPrefs["subtitleMode"] ?: fromBlob("subtitle_mode") ?: "Default",
    )
}

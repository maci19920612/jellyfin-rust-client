package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.MediaStream

/**
 * The audio and subtitle menus, built the way the web client builds them (jf-web `models.rs`,
 * `MediaStreamDto::label`) from the server's media streams, so every client shows the same texts
 * in the same order. The streams are matched with the tracks the player (mpv, Media3) reports,
 * because only the player can switch to one: the entry carries the player's id.
 */
data class MenuTrack(val id: Int, val label: String, val selected: Boolean)

fun audioMenu(streams: List<MediaStream>, tracks: List<Track>): List<MenuTrack> = menu(streams, "Audio", tracks)

fun subtitleMenu(streams: List<MediaStream>, tracks: List<Track>): List<MenuTrack> = menu(streams, "Subtitle", tracks)

private fun menu(streams: List<MediaStream>, type: String, tracks: List<Track>): List<MenuTrack> {
    val ofType = streams.filter { it.type == type }
    val matched = if (ofType.isEmpty()) emptyList() else match(ofType, tracks)
    // Without streams to name them (an old download, a server that lists none), the player's own names.
    if (matched.isEmpty()) return tracks.map { MenuTrack(it.id, it.label(), it.selected) }
    return matched.map { (stream, track) -> MenuTrack(track.id, streamLabel(stream), track.selected) }
}

/**
 * Pairs each server stream with the player's track for it, in the server's order. Embedded and
 * external streams are matched among themselves. With as many tracks as streams they pair up in
 * order (both follow the file); when the player left a track out (a codec it can't decode) they
 * are matched by language and title, and a stream with no track is left out of the menu.
 */
private fun match(streams: List<MediaStream>, tracks: List<Track>): List<Pair<MediaStream, Track>> {
    val paired = HashMap<Int, Track>()
    for (external in listOf(false, true)) {
        val s = streams.filter { it.isExternal == external }
        val t = tracks.filter { it.external == external }
        if (s.size == t.size) {
            s.zip(t).forEach { (stream, track) -> paired[stream.index] = track }
            continue
        }
        // The closest pairs first, so a stream the player left out can't take another one's track.
        val used = HashSet<Track>()
        s.flatMap { stream -> t.map { Triple(stream, it, score(stream, it)) } }
            .filter { it.third >= 0 }
            .sortedByDescending { it.third } // stable: ties keep the file's order
            .forEach { (stream, track, _) ->
                if (stream.index !in paired && used.add(track)) paired[stream.index] = track
            }
    }
    return streams.mapNotNull { s -> paired[s.index]?.let { s to it } }
}

/** -1 when the track can't be the stream (another language), else higher for a closer match. */
private fun score(stream: MediaStream, track: Track): Int {
    val sl = languageKey(stream.language)
    val tl = languageKey(track.language)
    var score = 0
    if (sl != tl) {
        if (sl.isNotEmpty() && tl.isNotEmpty()) return -1
    } else {
        score += if (sl.isNotEmpty()) 2 else 1 // two unnamed languages still agree
    }
    val st = stream.title?.trim().orEmpty()
    val tt = track.title?.trim().orEmpty()
    if (st.isNotEmpty() && st.equals(tt, ignoreCase = true)) score += 1
    return score
}

/** The language as a comparable key: "eng" and "en" are one, "und" and nothing are none. */
private fun languageKey(code: String?): String {
    val c = code?.trim()?.lowercase().orEmpty()
    return if (c.isEmpty() || c == "und") "" else languageName(c)
}

/** The web's label of a stream: flags, language, title, codec, channels and "Default", joined with " - ". */
fun streamLabel(s: MediaStream): String {
    val parts = mutableListOf<String>()
    if (s.isForced) parts += "Forced"
    s.language?.takeIf { it.isNotBlank() }?.let { parts += languageName(it) }
    s.title?.takeIf { it.isNotBlank() && parts.none { p -> p.equals(it, ignoreCase = true) } }?.let { parts += it.trim() }
    s.codec?.takeIf { it.isNotBlank() }?.let {
        parts += when (val c = it.lowercase()) {
            "eac3" -> "Dolby Digital+"
            "ac3" -> "Dolby Digital"
            "subrip", "srt" -> "SUBRIP"
            else -> c.uppercase()
        }
    }
    s.channels?.let {
        parts += when (it) {
            6 -> "5.1"
            8 -> "7.1"
            2 -> "Stereo"
            1 -> "Mono"
            else -> "${it}ch"
        }
    }
    if (s.isDefault) parts += "Default"
    if (parts.isNotEmpty()) return parts.joinToString(" - ")
    return s.displayTitle?.takeIf { it.isNotBlank() } ?: "Track ${s.index}"
}

/** The web's language names (`lang_display`); a code it doesn't know is shown upper-cased. */
fun languageName(code: String): String {
    val c = code.trim().lowercase()
    return LANGUAGES[c] ?: c.uppercase()
}

private val LANGUAGES: Map<String, String> = buildMap {
    fun add(name: String, vararg codes: String) = codes.forEach { put(it, name) }
    add("English", "eng", "en")
    add("Hungarian", "hun", "hu")
    add("German", "ger", "deu", "de")
    add("French", "fre", "fra", "fr")
    add("Spanish", "spa", "es")
    add("Italian", "ita", "it")
    add("Portuguese", "por", "pt")
    add("Russian", "rus", "ru")
    add("Japanese", "jpn", "ja")
    add("Korean", "kor", "ko")
    add("Chinese", "chi", "zho", "zh")
    add("Arabic", "ara", "ar")
    add("Polish", "pol", "pl")
    add("Dutch", "dut", "nld", "nl")
    add("Swedish", "swe", "sv")
    add("Norwegian", "nor", "nob", "no")
    add("Danish", "dan", "da")
    add("Finnish", "fin", "fi")
    add("Czech", "cze", "ces", "cs")
    add("Turkish", "tur", "tr")
    add("Ukrainian", "ukr", "uk")
    add("Greek", "gre", "ell", "el")
    add("Hebrew", "heb", "he")
    add("Hindi", "hin", "hi")
    add("Romanian", "rum", "ron", "ro")
    add("Thai", "tha", "th")
    add("Vietnamese", "vie", "vi")
    add("Indonesian", "ind", "id")
    add("Malay", "may", "msa", "ms")
    add("Filipino", "fil", "tl")
    add("Tamil", "tam", "ta")
    add("Telugu", "tel", "te")
    add("Kannada", "kan", "kn")
    add("Malayalam", "mal", "ml")
}

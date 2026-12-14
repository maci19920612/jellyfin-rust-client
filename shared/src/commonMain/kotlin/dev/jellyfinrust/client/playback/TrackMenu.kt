package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.MediaStream

/**
 * The audio and subtitle menus, built the way the web client builds them (jf-web `models.rs`,
 * `MediaStreamDto::label`) from the server's media streams, so every client shows the same texts
 * in the same order. The streams are matched with the tracks the player (mpv, Media3) reports,
 * because only the player can switch to one: the entry carries the player's id.
 */
data class MenuTrack(
    val id: Int,
    val label: String,
    val selected: Boolean,
    /** The server's stream this entry is, or null for a track the player has that the server doesn't list. */
    val streamIndex: Int? = null,
)

fun audioMenu(streams: List<MediaStream>, tracks: List<Track>): List<MenuTrack> = menu(streams, "Audio", tracks)

fun subtitleMenu(streams: List<MediaStream>, tracks: List<Track>): List<MenuTrack> = menu(streams, "Subtitle", tracks)

/**
 * The server's streams in the server's order, then any track of the player's own that no stream
 * matched, under its own name: a track that is playing is never left out of the menu.
 */
private fun menu(streams: List<MediaStream>, type: String, tracks: List<Track>): List<MenuTrack> {
    val ofType = streams.filter { it.type == type }
    val paired = if (ofType.isEmpty()) emptyMap() else match(ofType, tracks)
    val named = ofType.mapNotNull { s -> paired[s.index]?.let { MenuTrack(it.id, streamLabel(s), it.selected, s.index) } }
    val taken = paired.values.toSet()
    return named + tracks.filter { it !in taken }.map { MenuTrack(it.id, it.label(), it.selected) }
}

/**
 * Pairs the server's streams with the player's tracks, by stream index. An external subtitle's
 * track says which stream it was added for (mpv and Media3 list them in the order they loaded, not
 * the order they were added), and that decides. The rest pair up in order when the player has as
 * many tracks as there are streams and they all agree, else by language, codec and title, closest
 * first, so a stream the player left out (a codec it can't decode) can't take another one's track.
 * A pair whose languages are both known and differ is never made.
 */
private fun match(streams: List<MediaStream>, tracks: List<Track>): Map<Int, Track> {
    val paired = HashMap<Int, Track>()
    val used = HashSet<Track>()
    fun pair(stream: MediaStream, track: Track) {
        paired[stream.index] = track
        used += track
    }
    for (track in tracks) {
        val stream = track.streamIndex?.let { i -> streams.firstOrNull { it.index == i && it.isExternal } } ?: continue
        if (stream.index !in paired && score(stream, track) >= 0) pair(stream, track)
    }
    for (external in listOf(false, true)) {
        val s = streams.filter { it.isExternal == external && it.index !in paired }
        val t = tracks.filter { it.external == external && it !in used && (!external || it.streamIndex == null) }
        if (s.size == t.size && s.zip(t).all { (stream, track) -> score(stream, track) >= 0 }) {
            s.zip(t).forEach { (stream, track) -> pair(stream, track) }
            continue
        }
        s.flatMap { stream -> t.map { Triple(stream, it, score(stream, it)) } }
            .filter { it.third >= 0 }
            .sortedByDescending { it.third } // stable: ties keep the file's order
            .forEach { (stream, track, _) -> if (stream.index !in paired && track !in used) pair(stream, track) }
    }
    return paired
}

/** -1 when the track cannot be the stream (both languages known, and different), else higher for a closer match. */
private fun score(stream: MediaStream, track: Track): Int {
    val sl = languageKeys(stream.language)
    val tl = languageKeys(track.language)
    var score = 0
    if (sl.isNotEmpty() && tl.isNotEmpty()) {
        if (sl.intersect(tl).isEmpty()) return -1
        score += 2
    } else if (sl.isEmpty() && tl.isEmpty()) {
        score += 1 // two unnamed languages still agree
    }
    val sc = codecKey(stream.codec)
    if (sc.isNotEmpty() && sc == codecKey(track.codec)) score += 1
    val st = stream.title?.trim().orEmpty()
    val tt = track.title?.trim().orEmpty()
    if (st.isNotEmpty() && st.equals(tt, ignoreCase = true)) score += 1
    return score
}

/**
 * A codec as one key whatever the source calls it: the server says "truehd" and "subrip", mpv
 * "ac3", Media3 "true-hd", "vnd.dts", "mp4a.40.2" or "x-subrip".
 */
fun codecKey(codec: String?): String {
    val c = codec?.lowercase()?.filter { it.isLetterOrDigit() }.orEmpty()
    return when {
        c.isEmpty() -> ""
        c.startsWith("mp4a") || c == "aac" || c == "aaclc" -> "aac"
        c == "eac3" || c == "ec3" || c == "eac3joc" -> "eac3"
        c == "ac3" -> "ac3"
        "truehd" in c || c == "mlp" -> "truehd"
        "dts" in c && ("hd" in c || "ma" in c) -> "dtshd"
        "dts" in c -> "dts"
        c == "mp3" || c == "mpeg" || c == "mp2" -> "mp3"
        "subrip" in c || c == "srt" -> "subrip"
        c == "ass" || c == "ssa" || c.endsWith("ssa") -> "ass"
        c == "vtt" || c == "webvtt" || c.endsWith("vtt") -> "vtt"
        "pgs" in c -> "hdmvpgssubtitle"
        else -> c
    }
}

private val SERVER_SUBTITLE_URL = Regex("""/Subtitles/(\d+)/""")
private val DOWNLOADED_SUBTITLE = Regex("""[/\\](\d+)\.[A-Za-z0-9]+$""")

/**
 * The server stream index an external subtitle file was added for, read from where the player says
 * it got it: the server's `.../Subtitles/{index}/Stream.srt` URL, or a download's `subs/{index}.vtt`.
 */
fun externalSubtitleIndex(filename: String?): Int? {
    val name = filename?.substringBefore('?') ?: return null
    (SERVER_SUBTITLE_URL.find(name) ?: DOWNLOADED_SUBTITLE.find(name))?.let { return it.groupValues[1].toIntOrNull() }
    return null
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
